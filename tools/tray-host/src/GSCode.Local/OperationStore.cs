using System.Text.Json;

namespace GSCode.Local;

public sealed record ProcessOwner(int Pid, long StartTimeUtcTicks, string Executable, Guid LeaseId);
public sealed record Operation(Guid RequestId, string RequestHash, string Action, string ProjectId, string ProfileId,
    string State, DateTimeOffset CreatedAt, DateTimeOffset UpdatedAt, ProcessOwner? Owner = null,
    int? ExitCode = null, string? ErrorCode = null, bool CancelRequested = false, Guid? ReusedRequestId = null)
{
    public int SchemaVersion { get; init; } = 1;
    public bool IsTerminal => State is "succeeded" or "failed" or "cancelled" or "interrupted";
}

public sealed class OperationStore
{
    private readonly string directory;
    private readonly FileStream ownerLock;

    public OperationStore(string root)
    {
        HostIdentity.SecureDirectory(root);
        directory = Path.Combine(root, "requests");
        HostIdentity.SecureDirectory(directory);
        // 상태 경로가 우연히 겹쳐도 두 본체가 같은 기록을 수정하지 못한다.
        ownerLock = new FileStream(Path.Combine(root, "owner.lock"), FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
    }

    public IReadOnlyList<Operation> Load()
    {
        var records = new List<Operation>();
        foreach (var file in Directory.EnumerateFiles(directory, "*.json"))
        {
            if (new FileInfo(file).Length > Protocol.MaxBytes || File.GetAttributes(file).HasFlag(FileAttributes.ReparsePoint))
                throw new IOException("Invalid operation record");
            var record = JsonSerializer.Deserialize<Operation>(File.ReadAllBytes(file), Protocol.Json);
            if (record is null || record.SchemaVersion != 1 || record.RequestId == Guid.Empty ||
                Path.GetFileNameWithoutExtension(file) != record.RequestId.ToString("N") ||
                record.State is not ("accepted" or "running" or "succeeded" or "failed" or "cancelled" or "interrupted") ||
                string.IsNullOrEmpty(record.RequestHash)) throw new IOException("Invalid operation record");
            records.Add(record);
        }
        return records;
    }

    public void Save(Operation record)
    {
        var path = Path.Combine(directory, $"{record.RequestId:N}.json");
        var temp = Path.Combine(directory, $"{record.RequestId:N}.{Guid.NewGuid():N}.tmp");
        var bytes = JsonSerializer.SerializeToUtf8Bytes(record, Protocol.Json);
        using (var stream = new FileStream(temp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 4096, FileOptions.WriteThrough))
        {
            stream.Write(bytes);
            stream.Flush(true);
        }
        // 백신·인덱서의 짧은 읽기 잠금만 재시도한다. 저장 실패를 성공으로 처리하지 않는다.
        for (var attempt = 0; ; attempt++)
        {
            try
            {
                if (File.Exists(path)) File.Replace(temp, path, null);
                else File.Move(temp, path);
                break;
            }
            catch (IOException error) when ((error.HResult & 0xffff) is 32 or 33 && attempt < 5)
            { Thread.Sleep(50 * (attempt + 1)); }
        }
    }

    public void Close() => ownerLock.Dispose();
}
