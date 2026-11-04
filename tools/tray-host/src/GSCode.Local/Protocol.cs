using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace GSCode.Local;

public sealed record Payload(string? ProjectId = null, string? ProfileId = null, Guid? TargetRequestId = null);
public sealed record Request(int ProtocolVersion, Guid RequestId, string Action, Payload? Payload = null);
public sealed record Reply(Guid RequestId, Guid HostInstanceId, string HostState, bool Success,
    string? ErrorCode = null, Operation? Operation = null, int HostPid = 0, int ActiveCount = 0)
{
    public int ProtocolVersion { get; init; } = 1;
}

public sealed class RequestException(string code) : Exception(code)
{
    public string Code { get; } = code;
}

public static partial class Protocol
{
    public const int MaxBytes = 65536;
    public static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        PropertyNameCaseInsensitive = false,
        MaxDepth = 16
    };

    [GeneratedRegex("^[1-9][0-9]{0,17}$")]
    private static partial Regex ProjectPattern();
    [GeneratedRegex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")]
    private static partial Regex ProfilePattern();

    public static void Validate(Request request)
    {
        if (request.ProtocolVersion != 1) throw new RequestException("unsupported_version");
        if (request.RequestId == Guid.Empty) throw new RequestException("invalid_request");
        var p = request.Payload;
        switch (request.Action)
        {
            case "host.status":
            case "host.shutdown":
                if (p is not null) throw new RequestException("invalid_request");
                break;
            case "request.status":
            case "request.cancel":
                if (p?.TargetRequestId is null || p.TargetRequestId == Guid.Empty || p.ProjectId is not null || p.ProfileId is not null)
                    throw new RequestException("invalid_request");
                break;
            case "runtime.start":
            case "test.run":
                if (p?.ProjectId is null || !ProjectPattern().IsMatch(p.ProjectId) ||
                    p.ProfileId is null || !ProfilePattern().IsMatch(p.ProfileId) || p.TargetRequestId is not null)
                    throw new RequestException("invalid_request");
                break;
            default:
                throw new RequestException("unsupported_action");
        }
    }

    public static string Hash(Request request) => Convert.ToHexString(SHA256.HashData(
        JsonSerializer.SerializeToUtf8Bytes(new { request.ProtocolVersion, request.Action, request.Payload }, Json)));

    public static async Task WriteAsync<T>(Stream stream, T value, CancellationToken cancellation)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(value, Json);
        if (bytes.Length > MaxBytes) throw new RequestException("invalid_request");
        var header = new byte[4];
        BinaryPrimitives.WriteInt32LittleEndian(header, bytes.Length);
        await stream.WriteAsync(header, cancellation);
        await stream.WriteAsync(bytes, cancellation);
        await stream.FlushAsync(cancellation);
    }

    public static async Task<T> ReadAsync<T>(Stream stream, CancellationToken cancellation)
    {
        var header = new byte[4];
        await stream.ReadExactlyAsync(header, cancellation);
        var size = BinaryPrimitives.ReadInt32LittleEndian(header);
        if (size is <= 0 or > MaxBytes) throw new RequestException("invalid_request");
        var bytes = new byte[size];
        await stream.ReadExactlyAsync(bytes, cancellation);
        using var document = JsonDocument.Parse(bytes, new JsonDocumentOptions { MaxDepth = 16 });
        CheckUniqueProperties(document.RootElement);
        return JsonSerializer.Deserialize<T>(bytes, Json) ?? throw new RequestException("invalid_request");
    }

    private static void CheckUniqueProperties(JsonElement element)
    {
        if (element.ValueKind == JsonValueKind.Object)
        {
            var names = new HashSet<string>(StringComparer.Ordinal);
            foreach (var property in element.EnumerateObject())
            {
                if (!names.Add(property.Name)) throw new RequestException("invalid_request");
                CheckUniqueProperties(property.Value);
            }
        }
        else if (element.ValueKind == JsonValueKind.Array)
            foreach (var value in element.EnumerateArray()) CheckUniqueProperties(value);
    }
}
