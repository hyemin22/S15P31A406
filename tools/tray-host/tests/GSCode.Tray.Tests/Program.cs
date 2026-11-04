using System.Diagnostics;
using System.IO.Pipes;
using System.Text;
using System.Text.Json;
using GSCode.Local;

var suite = new Suite();
return await suite.RunAsync();

internal sealed class Suite
{
    private readonly string root;
    private readonly string artifacts;
    private readonly string host;
    private readonly string fixture;
    private readonly List<object> results = [];

    public Suite()
    {
        var directory = new DirectoryInfo(AppContext.BaseDirectory);
        while (directory is not null && !File.Exists(Path.Combine(directory.FullName, "GSCode.Tray.slnx"))) directory = directory.Parent;
        root = directory?.FullName ?? throw new IOException("Solution root not found");
        var configuration = new DirectoryInfo(AppContext.BaseDirectory).Parent!.Name;
        host = Path.Combine(root, "src", "GSCode.Tray", "bin", configuration, "net10.0-windows", "GSCode.Tray.exe");
        fixture = Path.Combine(root, "tests", "GSCode.ProcessFixture", "bin", configuration, "net10.0-windows", "GSCode.ProcessFixture.exe");
        artifacts = Path.Combine(root, "artifacts", DateTime.UtcNow.ToString("yyyyMMdd-HHmmss") + "-" + Guid.NewGuid().ToString("N")[..8]);
        Directory.CreateDirectory(artifacts);
    }

    public async Task<int> RunAsync()
    {
        (string Name, Func<Task> Run)[] tests =
        [
            ("strict protocol and bounded frame", ProtocolAsync),
            ("durable state recovery and corrupt state fail closed", RecoveryAsync),
            ("atomic state replacement retries a temporary reader lock", StateLockAsync),
            ("invalid profiles do not stop the host", InvalidProfilesAsync),
            ("argument escaping without shell execution", ArgumentsAsync),
            ("concurrent duplicate requests and project ownership", DeduplicationAsync),
            ("cancel timeout and bounded active operations", CancellationAsync),
            ("20 concurrent cold starts crash recovery and process tree cleanup", SingletonAsync),
            ("unresponsive owner cannot create a second host", UnresponsiveAsync),
            ("real WinForms tray lifecycle without main window", TrayAsync),
            ("Node and Java process cleanup", RuntimesAsync),
            ("PGlite close persistence directory lock and crash recovery", PgliteAsync)
        ];
        var failures = 0;
        foreach (var test in tests)
        {
            var started = Stopwatch.StartNew();
            try
            {
                await test.Run();
                Console.WriteLine($"PASS {test.Name} ({started.Elapsed.TotalSeconds:F1}s)");
                results.Add(new { test.Name, Passed = true, Seconds = started.Elapsed.TotalSeconds });
            }
            catch (Exception error)
            {
                failures++;
                Console.WriteLine($"FAIL {test.Name}: {error}");
                results.Add(new { test.Name, Passed = false, Error = error.ToString() });
            }
        }
        File.WriteAllText(Path.Combine(artifacts, "results.json"), JsonSerializer.Serialize(results, new JsonSerializerOptions { WriteIndented = true }));
        Console.WriteLine($"{tests.Length - failures}/{tests.Length} passed. Report: {artifacts}");
        return failures == 0 ? 0 : 1;
    }

    private static async Task ProtocolAsync()
    {
        var request = new Request(1, Guid.NewGuid(), "runtime.start", new Payload("1", "dev"));
        Protocol.Validate(request);
        Throws<RequestException>(() => Protocol.Validate(request with { ProtocolVersion = 2 }));
        Throws<RequestException>(() => Protocol.Validate(request with { Action = "shell.run" }));
        Throws<RequestException>(() => Protocol.Validate(request with { Payload = new Payload("../1", "dev") }));
        Throws<RequestException>(() => Protocol.Validate(request with { RequestId = Guid.Empty }));
        var malicious = Encoding.UTF8.GetBytes("{\"protocolVersion\":1,\"protocolVersion\":2,\"requestId\":\"" + Guid.NewGuid() + "\",\"action\":\"host.status\"}");
        using var duplicate = new MemoryStream();
        duplicate.Write(BitConverter.GetBytes(malicious.Length)); duplicate.Write(malicious); duplicate.Position = 0;
        await ThrowsAsync<RequestException>(() => Protocol.ReadAsync<Request>(duplicate, CancellationToken.None));
        using var oversized = new MemoryStream(BitConverter.GetBytes(Protocol.MaxBytes + 1));
        await ThrowsAsync<RequestException>(() => Protocol.ReadAsync<Request>(oversized, CancellationToken.None));
        using var valid = new MemoryStream();
        await Protocol.WriteAsync(valid, request, CancellationToken.None); valid.Position = 0;
        Equal(request, await Protocol.ReadAsync<Request>(valid, CancellationToken.None));
    }

    private async Task RecoveryAsync()
    {
        var directory = NewDirectory("recovery");
        var id = Guid.NewGuid();
        using var current = Process.GetCurrentProcess();
        var owner = new ProcessOwner(current.Id, current.StartTime.ToUniversalTime().Ticks, Environment.ProcessPath!, Guid.NewGuid());
        Check(OwnedProcess.Matches(owner), "Current process ownership must match");
        Check(!OwnedProcess.Matches(owner with { StartTimeUtcTicks = 1 }), "PID reuse must not match");
        var store = new OperationStore(directory);
        var request = new Request(1, id, "test.run", new Payload("1", "check"));
        store.Save(new Operation(id, Protocol.Hash(request), request.Action, "1", "check", "running", DateTimeOffset.UtcNow, DateTimeOffset.UtcNow, owner));
        store.Close();
        await using (var engine = new OperationEngine(directory))
        {
            var reply = await engine.HandleAsync(new Request(1, Guid.NewGuid(), "request.status", new Payload(TargetRequestId: id)));
            Equal("interrupted", reply.Operation!.State);
            Equal("owner_still_present", reply.Operation.ErrorCode);
            Equal("interrupted", (await engine.HandleAsync(request)).Operation!.State);
            Check(!current.HasExited, "Recovery must not kill an observed process");
        }
        var broken = NewDirectory("corrupt");
        Directory.CreateDirectory(Path.Combine(broken, "requests"));
        var file = Path.Combine(broken, "requests", $"{Guid.NewGuid():N}.json");
        File.WriteAllText(file, "{broken");
        Throws<JsonException>(() => new OperationEngine(broken));
        Equal("{broken", File.ReadAllText(file));
    }

    private async Task ArgumentsAsync()
    {
        var directory = NewDirectory("arguments");
        string[] values = ["한글 경로", "", "a\"b", "end\\", "x\\\"y", "$(calc)", "a&b"];
        var profile = Profile("1", "args", directory, "args") with { Arguments = ["args", directory, .. values] };
        using var process = OwnedProcess.CreateSuspended(profile);
        process.Resume();
        using var timeout = new CancellationTokenSource(10000);
        Equal(0, (await process.WaitAsync(timeout.Token)).ExitCode);
        var actual = JsonSerializer.Deserialize<string[]>(File.ReadAllText(Path.Combine(directory, "args.json")))!;
        Check(values.SequenceEqual(actual), "Windows argument quoting must preserve all arguments");
    }

    private async Task StateLockAsync()
    {
        var directory = NewDirectory("state-lock");
        var store = new OperationStore(directory);
        try
        {
            var record = new Operation(Guid.NewGuid(), "hash", "test.run", "1", "dev", "accepted", DateTimeOffset.UtcNow, DateTimeOffset.UtcNow);
            store.Save(record);
            using var reader = new FileStream(Path.Combine(directory, "requests", $"{record.RequestId:N}.json"), FileMode.Open, FileAccess.Read, FileShare.Read);
            var save = Task.Run(() => store.Save(record with { State = "succeeded" }));
            await Task.Delay(120);
            Check(!save.IsCompleted, "Replacement must wait for reader lock");
            reader.Dispose();
            await save;
            Equal("succeeded", store.Load().Single().State);
        }
        finally { store.Close(); }
    }

    private async Task InvalidProfilesAsync()
    {
        var directory = NewDirectory("bad-profiles");
        await using var engine = new OperationEngine(directory);
        foreach (var json in new[] { "{broken", "[null]", "[{\"projectId\":\"1\",\"profileId\":\"dev\"}]" })
        {
            File.WriteAllText(Path.Combine(directory, "profiles.json"), json);
            var response = await engine.HandleAsync(new Request(1, Guid.NewGuid(), "runtime.start", new Payload("1", "dev")));
            Equal("invalid_profile", response.ErrorCode);
            Equal("ready", engine.State);
        }
    }

    private async Task DeduplicationAsync()
    {
        var directory = NewDirectory("dedup");
        var work = NewDirectory("dedup-work");
        SaveProfiles(directory, [Profile("1", "dev", work, "hold"), Profile("1", "other", work, "hold")]);
        await using var engine = new OperationEngine(directory);
        var request = new Request(1, Guid.NewGuid(), "runtime.start", new Payload("1", "dev"));
        var replies = await Task.WhenAll(Enumerable.Range(0, 20).Select(_ => engine.HandleAsync(request)));
        Check(replies.All(r => r.Success), "Duplicate requests must all be acknowledged");
        await UntilAsync(() => File.Exists(Path.Combine(work, "ready")));
        Equal(1, File.ReadAllLines(Path.Combine(work, "starts.txt")).Length);
        var conflict = await engine.HandleAsync(request with { Payload = new Payload("1", "other") });
        Equal("conflict", conflict.ErrorCode);
        var alias = request with { RequestId = Guid.NewGuid() };
        var reused = await engine.HandleAsync(alias);
        Equal(request.RequestId, reused.Operation!.RequestId);
        Equal("project_busy", (await engine.HandleAsync(new Request(1, Guid.NewGuid(), "test.run", new Payload("1", "dev")))).ErrorCode);
        var cancel = await engine.HandleAsync(new Request(1, Guid.NewGuid(), "request.cancel", new Payload(TargetRequestId: alias.RequestId)));
        Check(cancel.Success, "Alias cancellation");
        await WaitTerminalAsync(engine, request.RequestId);
        Equal("cancelled", (await engine.HandleAsync(request)).Operation!.State);
        Equal("cancelled", (await engine.HandleAsync(alias)).Operation!.State);
        Check(File.Exists(Path.Combine(work, "closed")), "Graceful stdin stop must run");
    }

    private async Task CancellationAsync()
    {
        var directory = NewDirectory("cancel");
        var work = NewDirectory("timeout-work");
        var profiles = Enumerable.Range(1, 18).Select(n => Profile(n.ToString(), "dev", NewDirectory($"bounded-{n}"), "ignore")).ToList();
        profiles.Add(Profile("100", "timeout", work, "ignore") with { TimeoutSeconds = 1, GracePeriodMs = 200 });
        SaveProfiles(directory, profiles.ToArray());
        await using var engine = new OperationEngine(directory);
        var request = new Request(1, Guid.NewGuid(), "test.run", new Payload("100", "timeout"));
        Check((await engine.HandleAsync(request)).Success, "Timeout request accepted");
        var terminal = await WaitTerminalAsync(engine, request.RequestId);
        Equal("failed", terminal.State);
        Equal("forced_stop", terminal.ErrorCode);
        Check(terminal.Owner is null || !OwnedProcess.Matches(terminal.Owner), "Timed out child must exit");
        for (var n = 1; n <= 16; n++)
            Check((await engine.HandleAsync(new Request(1, Guid.NewGuid(), "runtime.start", new Payload(n.ToString(), "dev")))).Success, "Within active limit");
        Equal("host_busy", (await engine.HandleAsync(new Request(1, Guid.NewGuid(), "runtime.start", new Payload("17", "dev")))).ErrorCode);
        await engine.DrainAsync();
        Equal("host_busy", (await engine.HandleAsync(new Request(1, Guid.NewGuid(), "runtime.start", new Payload("18", "dev")))).ErrorCode);
    }

    private async Task SingletonAsync()
    {
        var scope = Guid.NewGuid();
        var identity = HostIdentity.Current(scope, artifacts);
        var work = NewDirectory("tree");
        SaveProfiles(identity.StateDirectory, [Profile("1", "dev", work, "spawn")]);
        var request = new Request(1, Guid.NewGuid(), "runtime.start", new Payload("1", "dev"));
        var hosts = new List<Process>();
        using var outsider = StartFixture("ignore", NewDirectory("outsider"));
        try
        {
            for (var n = 0; n < 20; n++) hosts.Add(StartHost(scope, request));
            var reply = await PipeClient.SendAsync(identity, new Request(1, Guid.NewGuid(), "host.status"));
            var owner = hosts.Single(p => p.Id == reply.HostPid);
            foreach (var other in hosts.Where(p => p.Id != reply.HostPid))
            {
                await other.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(20));
                Equal(0, other.ExitCode);
            }
            Equal(1, hosts.Count(p => !p.HasExited));
            await UntilAsync(() => File.Exists(Path.Combine(work, "child", "ready")));
            Equal(1, File.ReadAllLines(Path.Combine(work, "starts.txt")).Length);
            var childPid = int.Parse(File.ReadAllText(Path.Combine(work, "child.pid")));
            var parentPid = int.Parse(File.ReadAllText(Path.Combine(work, "ready")));
            owner.Kill(); await owner.WaitForExitAsync();
            await UntilAsync(() => !Alive(parentPid) && !Alive(childPid));
            Check(!outsider.HasExited, "Unowned process must be preserved");
            using var restarted = StartHost(scope);
            try
            {
                var recovered = await PipeClient.SendAsync(identity, new Request(1, Guid.NewGuid(), "request.status", new Payload(TargetRequestId: request.RequestId)));
                Equal("interrupted", recovered.Operation!.State);
                Equal(1, File.ReadAllLines(Path.Combine(work, "starts.txt")).Length);
                // 느린 클라이언트 한 개가 다른 연결을 막지 않는다.
                using var stalled = new NamedPipeClientStream(".", identity.PipeName, PipeDirection.InOut);
                await stalled.ConnectAsync(2000);
                stalled.Write([1, 0]);
                var healthy = await PipeClient.SendAsync(identity, new Request(1, Guid.NewGuid(), "host.status"));
                Check(healthy.Success, "Other pipe slots remain responsive");
                stalled.Dispose();
                await StopHostAsync(identity, restarted);
            }
            finally { KillOwned(restarted); }
        }
        finally
        {
            foreach (var process in hosts) { KillOwned(process); process.Dispose(); }
            KillOwned(outsider);
        }
    }

    private async Task UnresponsiveAsync()
    {
        var scope = Guid.NewGuid();
        var identity = HostIdentity.Current(scope, artifacts);
        using var ready = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var owner = new Thread(() =>
        {
            using var mutex = identity.CreateMutex();
            mutex.WaitOne(); ready.Set(); release.Wait(); mutex.ReleaseMutex();
        });
        owner.Start(); ready.Wait();
        try
        {
            using var candidate = StartHost(scope);
            try
            {
                await candidate.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(20));
                Equal(2, candidate.ExitCode);
                Check(!Directory.Exists(Path.Combine(identity.StateDirectory, "requests")), "No second owner may initialize state");
            }
            finally { KillOwned(candidate); }
        }
        finally { release.Set(); owner.Join(); }
    }

    private async Task TrayAsync()
    {
        var scope = Guid.NewGuid();
        var identity = HostIdentity.Current(scope, artifacts);
        using var owner = StartHost(scope, headless: false);
        try
        {
            var reply = await PipeClient.SendAsync(identity, new Request(1, Guid.NewGuid(), "host.status"));
            Equal(owner.Id, reply.HostPid);
            Equal(nint.Zero, owner.MainWindowHandle);
            using var forwarded = StartHost(scope, headless: false);
            await forwarded.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(10));
            Equal(0, forwarded.ExitCode);
            await StopHostAsync(identity, owner);
            using var again = StartHost(scope, headless: false);
            try
            {
                var next = await PipeClient.SendAsync(identity, new Request(1, Guid.NewGuid(), "host.status"));
                Check(next.HostInstanceId != reply.HostInstanceId, "Restart creates a new host instance");
                await StopHostAsync(identity, again);
            }
            finally { KillOwned(again); }
        }
        finally { KillOwned(owner); }
    }

    private async Task RuntimesAsync()
    {
        var node = FindExecutable("node.exe");
        var java = FindExecutable("java.exe");
        var directory = NewDirectory("runtimes");
        var script = Path.Combine(directory, "wait.mjs");
        File.WriteAllText(script, "process.stdin.resume(); process.stdin.on('data', () => process.exit(0));");
        var source = Path.Combine(directory, "Wait.java");
        File.WriteAllText(source, "class Wait { public static void main(String[] args) throws Exception { System.in.read(); } }");
        foreach (var (executable, argument) in new[] { (node, script), (java, source) })
        {
            var profile = new RunProfile("1", "runtime", executable, directory, [argument], StopLine: "stop", GracePeriodMs: 3000);
            using var child = OwnedProcess.CreateSuspended(profile); child.Resume();
            using var stop = new CancellationTokenSource(1000);
            await child.WaitAsync(stop.Token);
            Check(!OwnedProcess.Matches(child.Owner), "Owned Node/Java must exit");
        }
    }

    private async Task PgliteAsync()
    {
        var probe = Path.GetFullPath(Path.Combine(root, "..", "pglite-probe"));
        Check(Directory.Exists(Path.Combine(probe, "node_modules", "@electric-sql", "pglite")), "Run npm ci for tools/pglite-probe first");
        var work = NewDirectory("pglite");
        var data = Path.Combine(work, "database"); Directory.CreateDirectory(data);
        var script = Path.Combine(work, "db.mjs");
        File.WriteAllText(script, """
            import { pathToFileURL } from 'node:url';
            import { writeFileSync } from 'node:fs';
            import { createInterface } from 'node:readline';
            const [modulePath, data, result] = process.argv.slice(2);
            const { PGlite } = await import(pathToFileURL(modulePath));
            const db = new PGlite(data); await db.waitReady;
            await db.exec('CREATE TABLE IF NOT EXISTS counter (n INTEGER NOT NULL)');
            await db.exec('INSERT INTO counter VALUES (1)');
            const count = await db.query('SELECT count(*)::int AS n FROM counter');
            writeFileSync(result, JSON.stringify(count.rows[0]));
            const input = createInterface({input: process.stdin});
            input.on('line', async () => { input.close(); await db.close(); writeFileSync(result + '.closed', 'ok'); process.stdin.destroy(); });
            """);
        var resultFile = Path.Combine(work, "result.json");
        var profile = new RunProfile("1", "db", FindExecutable("node.exe"), work,
            [script, Path.Combine(probe, "node_modules", "@electric-sql", "pglite", "dist", "index.js"), data, resultFile],
            StopLine: "stop", GracePeriodMs: 5000, DataDirectory: data);
        var directory = NewDirectory("pglite-state"); SaveProfiles(directory, [profile]);
        await using (var engine = new OperationEngine(directory))
        {
            var request = new Request(1, Guid.NewGuid(), "runtime.start", new Payload("1", "db"));
            Check((await engine.HandleAsync(request)).Success, "DB accepted");
            await UntilAsync(() => File.Exists(resultFile), 20000);
            Equal(1, JsonDocument.Parse(File.ReadAllText(resultFile)).RootElement.GetProperty("n").GetInt32());
            Throws<IOException>(() => OwnedProcess.CreateSuspended(profile));
            await engine.HandleAsync(new Request(1, Guid.NewGuid(), "request.cancel", new Payload(TargetRequestId: request.RequestId)));
            var final = await WaitTerminalAsync(engine, request.RequestId);
            Check(final.ErrorCode != "forced_stop", "PGlite must close normally");
            Check(File.Exists(resultFile + ".closed"), "PGlite close acknowledged");
        }
        var scope = Guid.NewGuid(); var identity = HostIdentity.Current(scope, artifacts);
        SaveProfiles(identity.StateDirectory, [profile]);
        using var hostProcess = StartHost(scope, new Request(1, Guid.NewGuid(), "runtime.start", new Payload("1", "db")));
        try
        {
            await UntilAsync(() => ReadCount(resultFile) == 2, 20000);
            hostProcess.Kill(); await hostProcess.WaitForExitAsync();
        }
        finally { KillOwned(hostProcess); }
        // Job이 종료된 뒤 데이터 잠금이 풀리기를 기다린다. 임의 PID를 종료하지 않는다.
        await UntilAsync(() => CanLock(data));
        using var reopened = OwnedProcess.CreateSuspended(profile); reopened.Resume();
        await UntilAsync(() => ReadCount(resultFile) == 3, 20000);
        using var close = new CancellationTokenSource(); close.Cancel();
        Check(!(await reopened.WaitAsync(close.Token)).Forced, "Reopened PGlite closes normally");
    }

    private static int ReadCount(string path)
    {
        try { using var json = JsonDocument.Parse(File.ReadAllText(path)); return json.RootElement.GetProperty("n").GetInt32(); }
        catch (Exception error) when (error is IOException or JsonException) { return 0; }
    }
    private static bool CanLock(string directory)
    {
        try { using var file = new FileStream(Path.Combine(directory, ".gscode-owner.lock"), FileMode.Open, FileAccess.ReadWrite, FileShare.None); return true; }
        catch (IOException) { return false; }
    }
    private string NewDirectory(string name) { var path = Path.Combine(artifacts, name + "-" + Guid.NewGuid().ToString("N")[..8]); Directory.CreateDirectory(path); return path; }
    private RunProfile Profile(string project, string name, string directory, string mode) =>
        new(project, name, fixture, directory, [mode, directory], StopLine: "stop", GracePeriodMs: 300);
    private static void SaveProfiles(string directory, RunProfile[] profiles) { Directory.CreateDirectory(directory); File.WriteAllText(Path.Combine(directory, "profiles.json"), JsonSerializer.Serialize(profiles, Protocol.Json)); }
    private Process StartFixture(string mode, string directory)
    {
        var info = new ProcessStartInfo(fixture) { UseShellExecute = false, CreateNoWindow = true };
        info.ArgumentList.Add(mode); info.ArgumentList.Add(directory);
        return Process.Start(info)!;
    }
    private Process StartHost(Guid scope, Request? request = null, bool headless = true)
    {
        var info = new ProcessStartInfo(host) { UseShellExecute = false, CreateNoWindow = true };
        if (headless) info.ArgumentList.Add("--headless");
        info.ArgumentList.Add("--test-scope"); info.ArgumentList.Add(scope.ToString());
        info.ArgumentList.Add("--test-root"); info.ArgumentList.Add(artifacts);
        if (request is not null) { info.ArgumentList.Add("--request"); info.ArgumentList.Add(Convert.ToBase64String(JsonSerializer.SerializeToUtf8Bytes(request, Protocol.Json))); }
        return Process.Start(info)!;
    }
    private static async Task StopHostAsync(HostIdentity identity, Process process)
    {
        Check((await PipeClient.SendAsync(identity, new Request(1, Guid.NewGuid(), "host.shutdown"))).Success, "Shutdown ack");
        await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(15));
        Equal(0, process.ExitCode);
    }
    private static async Task<Operation> WaitTerminalAsync(OperationEngine engine, Guid id)
    {
        for (var i = 0; i < 150; i++)
        {
            var response = await engine.HandleAsync(new Request(1, Guid.NewGuid(), "request.status", new Payload(TargetRequestId: id)));
            if (response.Operation?.IsTerminal == true) return response.Operation;
            await Task.Delay(100);
        }
        throw new Exception("Operation did not terminate");
    }
    private static async Task UntilAsync(Func<bool> predicate, int timeout = 10000)
    {
        var elapsed = Stopwatch.StartNew();
        while (!predicate()) { if (elapsed.ElapsedMilliseconds > timeout) throw new TimeoutException(); await Task.Delay(50); }
    }
    private static bool Alive(int pid) { try { using var p = Process.GetProcessById(pid); return !p.HasExited; } catch (ArgumentException) { return false; } }
    private static void KillOwned(Process process) { if (!process.HasExited) { process.Kill(); process.WaitForExit(5000); } }
    private static string FindExecutable(string name)
    {
        foreach (var folder in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator))
        {
            var file = Path.Combine(folder.Trim('"'), name); if (File.Exists(file)) return Path.GetFullPath(file);
        }
        throw new IOException($"Required test runtime missing: {name}");
    }
    private static void Check(bool result, string message) { if (!result) throw new Exception(message); }
    private static void Equal<T>(T expected, T actual) { if (!EqualityComparer<T>.Default.Equals(expected, actual)) throw new Exception($"Expected {expected}, got {actual}"); }
    private static void Throws<T>(Action action) where T : Exception { try { action(); } catch (T) { return; } throw new Exception($"Expected {typeof(T).Name}"); }
    private static async Task ThrowsAsync<T>(Func<Task> action) where T : Exception { try { await action(); } catch (T) { return; } throw new Exception($"Expected {typeof(T).Name}"); }
}
