using System.IO.Pipes;
using System.Text.Json;

namespace GSCode.Local;

public sealed class PipeServer(HostIdentity identity, OperationEngine engine, Action shutdown) : IAsyncDisposable
{
    private readonly CancellationTokenSource stop = new();
    private readonly List<Task> workers = [];

    public void Start()
    {
        // 병렬 요청 수와 느린/잘못된 클라이언트의 점유 시간을 모두 제한한다.
        for (var i = 0; i < 8; i++) workers.Add(Task.Run(ListenAsync));
    }

    private async Task ListenAsync()
    {
        while (!stop.IsCancellationRequested)
        {
            try
            {
                await using var pipe = new NamedPipeServerStream(identity.PipeName, PipeDirection.InOut, 8,
                    PipeTransmissionMode.Byte, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
                await pipe.WaitForConnectionAsync(stop.Token);
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop.Token);
                timeout.CancelAfter(TimeSpan.FromSeconds(8));
                Request? request = null;
                Reply reply;
                try
                {
                    request = await Protocol.ReadAsync<Request>(pipe, timeout.Token);
                    reply = await engine.HandleAsync(request);
                }
                catch (Exception error) when (error is RequestException or JsonException)
                {
                    reply = new Reply(request?.RequestId ?? Guid.Empty, engine.InstanceId, engine.State, false, "invalid_request");
                }
                try { await Protocol.WriteAsync(pipe, reply, timeout.Token); }
                finally
                {
                    // 응답 유실로 종료 요청이 취소되지는 않는다. 새 작업은 이미 draining에서 거절된다.
                    if (request?.Action == "host.shutdown" && reply.Success) shutdown();
                }
            }
            catch (Exception error) when (error is IOException or OperationCanceledException) { }
            catch (UnauthorizedAccessException) { shutdown(); return; }
        }
    }

    public async ValueTask DisposeAsync()
    {
        stop.Cancel();
        await Task.WhenAll(workers);
        stop.Dispose();
    }
}

public static class PipeClient
{
    public static async Task<Reply> SendAsync(HostIdentity identity, Request request, int attempts = 3)
    {
        Protocol.Validate(request);
        for (var attempt = 0; attempt < attempts; attempt++)
        {
            using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            try
            {
                await using var pipe = new NamedPipeClientStream(".", identity.PipeName, PipeDirection.InOut,
                    PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
                await pipe.ConnectAsync(deadline.Token);
                await Protocol.WriteAsync(pipe, request, deadline.Token);
                var reply = await Protocol.ReadAsync<Reply>(pipe, deadline.Token);
                if (reply.ProtocolVersion != 1 || reply.RequestId != request.RequestId)
                    throw new RequestException("unsupported_version");
                return reply;
            }
            catch (Exception error) when (error is IOException or OperationCanceledException or TimeoutException)
            {
                if (attempt + 1 == attempts) throw new RequestException("host_unavailable");
                await Task.Delay(100 * (attempt + 1));
            }
        }
        throw new RequestException("host_unavailable");
    }
}
