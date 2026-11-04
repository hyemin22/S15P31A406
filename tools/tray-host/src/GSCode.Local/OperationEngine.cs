namespace GSCode.Local;

public sealed class OperationEngine : IAsyncDisposable
{
    private readonly OperationStore store;
    private readonly Profiles profiles;
    private readonly SemaphoreSlim gate = new(1, 1);
    private readonly Dictionary<Guid, Operation> operations = [];
    private readonly Dictionary<Guid, (CancellationTokenSource Cancel, Task Work)> running = [];
    private string state = "starting";
    public Guid InstanceId { get; } = Guid.NewGuid();
    public string State => Volatile.Read(ref state);
    public event Action? FatalError;

    public OperationEngine(string directory)
    {
        store = new OperationStore(directory);
        profiles = new Profiles(Path.Combine(directory, "profiles.json"));
        try
        {
            foreach (var record in store.Load()) operations.Add(record.RequestId, record);
            foreach (var record in operations.Values.ToArray())
            {
                if (record.ReusedRequestId is { } original)
                {
                    if (!operations.TryGetValue(original, out var target) || target.ReusedRequestId is not null)
                        throw new IOException("Invalid request alias");
                    continue;
                }
                if (!record.IsTerminal)
                {
                    // PID와 실행 파일이 맞더라도 옛 프로세스를 임의 인수하거나 종료하지 않는다.
                    var code = record.Owner is not null && OwnedProcess.Matches(record.Owner) ? "owner_still_present" : "host_restarted";
                    Save(record with { State = "interrupted", ErrorCode = code, UpdatedAt = DateTimeOffset.UtcNow });
                }
            }
            state = "ready";
        }
        catch { store.Close(); throw; }
    }

    public async Task<Reply> HandleAsync(Request request)
    {
        await gate.WaitAsync();
        try
        {
            Protocol.Validate(request);
            switch (request.Action)
            {
                case "host.status": return Response(request);
                case "host.shutdown":
                    state = "draining";
                    return Response(request);
                case "request.status":
                    return Response(request, Find(request.Payload!.TargetRequestId!.Value));
                case "request.cancel":
                    var target = Find(request.Payload!.TargetRequestId!.Value);
                    if (!target.IsTerminal)
                    {
                        Save(target with { CancelRequested = true, UpdatedAt = DateTimeOffset.UtcNow });
                        if (running.TryGetValue(target.RequestId, out var work)) work.Cancel.Cancel();
                    }
                    return Response(request, Find(target.RequestId));
                default: return Submit(request);
            }
        }
        catch (RequestException error) { return Response(request, success: false, code: error.Code); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.Text.Json.JsonException)
        {
            state = "draining";
            FatalError?.Invoke();
            return Response(request, success: false, code: "state_unavailable");
        }
        finally { gate.Release(); }
    }

    private Reply Submit(Request request)
    {
        var hash = Protocol.Hash(request);
        if (operations.TryGetValue(request.RequestId, out var existing))
            return existing.RequestHash == hash ? Response(request, Find(existing.RequestId))
                : Response(request, success: false, code: "conflict");
        if (state != "ready") throw new RequestException("host_busy");
        var payload = request.Payload!;
        var current = operations.Values.FirstOrDefault(o => o.ProjectId == payload.ProjectId && !o.IsTerminal && o.ReusedRequestId is null);
        var now = DateTimeOffset.UtcNow;
        var accepted = new Operation(request.RequestId, hash, request.Action, payload.ProjectId!, payload.ProfileId!, "accepted", now, now);
        if (current is not null)
        {
            if (current.Action == "runtime.start" && request.Action == current.Action && current.ProfileId == payload.ProfileId && !current.CancelRequested)
            {
                Save(accepted with { ReusedRequestId = current.RequestId });
                return Response(request, current);
            }
            return Response(request, current, false, "project_busy");
        }
        if (running.Count >= 16) throw new RequestException("host_busy");
        var profile = profiles.Find(payload.ProjectId!, payload.ProfileId!);
        Save(accepted); // 접수 ACK와 프로세스 생성보다 먼저 durable 기록을 만든다.
        var cancellation = new CancellationTokenSource();
        var work = Task.Run(() => ExecuteAsync(request.RequestId, profile, cancellation));
        running.Add(request.RequestId, (cancellation, work));
        return Response(request, accepted);
    }

    private async Task ExecuteAsync(Guid id, RunProfile profile, CancellationTokenSource cancellation)
    {
        var finalState = "failed";
        string? errorCode = null;
        int? exitCode = null;
        using var timeout = new CancellationTokenSource();
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(cancellation.Token, timeout.Token);
        OwnedProcess? child = null;
        try
        {
            await gate.WaitAsync();
            try
            {
                linked.Token.ThrowIfCancellationRequested();
                var record = operations[id];
                Save(record with { State = "running", UpdatedAt = DateTimeOffset.UtcNow });
                child = OwnedProcess.CreateSuspended(profile);
                Save(operations[id] with { Owner = child.Owner, UpdatedAt = DateTimeOffset.UtcNow });
                linked.Token.ThrowIfCancellationRequested();
                child.Resume();
                if (profile.TimeoutSeconds > 0) timeout.CancelAfter(TimeSpan.FromSeconds(profile.TimeoutSeconds));
            }
            finally { gate.Release(); }
            var result = await child.WaitAsync(linked.Token);
            exitCode = result.ExitCode;
            finalState = cancellation.IsCancellationRequested ? "cancelled" : timeout.IsCancellationRequested ? "failed" : exitCode == 0 ? "succeeded" : "failed";
            errorCode = result.Forced ? "forced_stop" : timeout.IsCancellationRequested ? "timeout" : exitCode != 0 && !cancellation.IsCancellationRequested ? "process_failed" : null;
        }
        catch (OperationCanceledException) { finalState = cancellation.IsCancellationRequested ? "cancelled" : "failed"; errorCode = cancellation.IsCancellationRequested ? null : "timeout"; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception or RequestException)
        { errorCode = error is RequestException requestError ? requestError.Code : "process_start_failed"; }
        finally
        {
            child?.Dispose();
            await gate.WaitAsync();
            try
            {
                Save(operations[id] with { State = finalState, ExitCode = exitCode, ErrorCode = errorCode, UpdatedAt = DateTimeOffset.UtcNow });
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException)
            {
                state = "draining";
                FatalError?.Invoke();
            }
            finally
            {
                running.Remove(id);
                cancellation.Dispose();
                gate.Release();
            }
        }
    }

    public async Task DrainAsync()
    {
        Task[] tasks;
        await gate.WaitAsync();
        try
        {
            state = "draining";
            tasks = running.Values.Select(w => w.Work).ToArray();
            foreach (var work in running.Values) work.Cancel.Cancel();
        }
        finally { gate.Release(); }
        await Task.WhenAll(tasks);
        state = "stopped";
    }

    public async ValueTask DisposeAsync()
    {
        await DrainAsync();
        store.Close();
        gate.Dispose();
    }

    private void Save(Operation record) { store.Save(record); operations[record.RequestId] = record; }
    private Operation Find(Guid id)
    {
        if (!operations.TryGetValue(id, out var record)) throw new RequestException("not_found");
        return record.ReusedRequestId is { } original ? operations[original] : record;
    }
    private Reply Response(Request request, Operation? operation = null, bool success = true, string? code = null) =>
        new(request.RequestId, InstanceId, state, success, code, operation, Environment.ProcessId, running.Count);
}
