using System.Diagnostics;
using System.Text.Json;
using GSCode.Local;

try
{
    if (args.Length == 0) throw new ArgumentException("start | status | stop | run | test | get | cancel");
    var values = new Dictionary<string, string>(StringComparer.Ordinal);
    for (var i = 1; i < args.Length; i += 2)
        if (i + 1 >= args.Length || !values.TryAdd(args[i], args[i + 1])) throw new RequestException("invalid_request");
    if (values.Keys.Any(k => k is not ("--id" or "--project" or "--profile" or "--target" or "--host" or "--test-scope" or "--test-root")))
        throw new RequestException("invalid_request");
    Guid? scope = values.TryGetValue("--test-scope", out var scopeText) ? Guid.Parse(scopeText) : null;
    if (scope.HasValue != values.ContainsKey("--test-root")) throw new RequestException("invalid_request");
    var identity = HostIdentity.Current(scope, values.GetValueOrDefault("--test-root"));
    var action = args[0] switch
    {
        "start" or "status" => "host.status",
        "stop" => "host.shutdown",
        "run" => "runtime.start",
        "test" => "test.run",
        "get" => "request.status",
        "cancel" => "request.cancel",
        _ => throw new RequestException("invalid_request")
    };
    var id = values.TryGetValue("--id", out var idText) ? Guid.Parse(idText) : Guid.NewGuid();
    var payload = action switch
    {
        "runtime.start" or "test.run" => new Payload(values.GetValueOrDefault("--project"), values.GetValueOrDefault("--profile")),
        "request.status" or "request.cancel" => new Payload(TargetRequestId: Guid.Parse(values["--target"])),
        _ => null
    };
    var request = new Request(1, id, action, payload);
    Protocol.Validate(request);
    if (args[0] == "start")
    {
        var host = Path.GetFullPath(values.GetValueOrDefault("--host") ?? Path.Combine(AppContext.BaseDirectory, "GSCode.Tray.exe"));
        if (!File.Exists(host)) throw new RequestException("host_missing");
        var start = new ProcessStartInfo(host) { UseShellExecute = false, CreateNoWindow = true };
        start.ArgumentList.Add("--request");
        start.ArgumentList.Add(Convert.ToBase64String(JsonSerializer.SerializeToUtf8Bytes(request, Protocol.Json)));
        if (scope is not null)
        {
            start.ArgumentList.Add("--test-scope"); start.ArgumentList.Add(scope.ToString()!);
            start.ArgumentList.Add("--test-root"); start.ArgumentList.Add(values["--test-root"]);
        }
        using var launched = Process.Start(start) ?? throw new RequestException("host_start_failed");
    }
    var response = await PipeClient.SendAsync(identity, request);
    Console.WriteLine(JsonSerializer.Serialize(response, Protocol.Json));
    return response.Success ? 0 : 2;
}
catch (Exception error) when (error is RequestException or ArgumentException or KeyNotFoundException or IOException or System.ComponentModel.Win32Exception)
{
    Console.Error.WriteLine(error is RequestException requestError ? requestError.Code : "invalid_request");
    return 2;
}
