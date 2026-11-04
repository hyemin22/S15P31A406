using System.Collections;
using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace GSCode.Local;

public sealed class OwnedProcess : IDisposable
{
    private readonly SafeKernelHandle job;
    private readonly SafeKernelHandle thread;
    private readonly Process process;
    private readonly StreamWriter input;
    private readonly FileStream? dataLock;
    private readonly RunProfile profile;
    private bool resumed;
    private bool disposed;
    public ProcessOwner Owner { get; }

    private OwnedProcess(SafeKernelHandle job, SafeKernelHandle thread, Process process,
        StreamWriter input, FileStream? dataLock, RunProfile profile)
    {
        this.job = job;
        this.thread = thread;
        this.process = process;
        this.input = input;
        this.dataLock = dataLock;
        this.profile = profile;
        Owner = new ProcessOwner(process.Id, process.StartTime.ToUniversalTime().Ticks,
            Path.GetFullPath(profile.Executable), Guid.NewGuid());
    }

    public static OwnedProcess CreateSuspended(RunProfile profile)
    {
        SafeKernelHandle? job = null;
        SafeKernelHandle? thread = null;
        SafeFileHandle? readPipe = null;
        SafeFileHandle? writePipe = null;
        SafeFileHandle? nullOutput = null;
        FileStream? dataLock = null;
        Process? process = null;
        StreamWriter? input = null;
        nint attributes = 0, jobs = 0, handles = 0, environment = 0;
        var initialized = false;
        try
        {
            if (profile.DataDirectory is not null)
            {
                if (File.GetAttributes(profile.DataDirectory).HasFlag(FileAttributes.ReparsePoint))
                    throw new RequestException("invalid_profile");
                dataLock = new FileStream(Path.Combine(profile.DataDirectory, ".gscode-owner.lock"),
                    FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
                // 본체가 죽어도 실제 DB 프로세스가 종료될 때까지 디렉터리 잠금을 유지한다.
                Check(Native.SetHandleInformation(dataLock.SafeFileHandle, 1, 1));
            }
            job = Native.CreateJobObjectW(0, null);
            Check(!job.IsInvalid);
            var limits = new Native.ExtendedLimit { Basic = new Native.BasicLimit { LimitFlags = 0x2000 } };
            Check(Native.SetInformationJobObject(job, 9, ref limits, (uint)Marshal.SizeOf<Native.ExtendedLimit>()));
            var security = new Native.SecurityAttributes { Length = Marshal.SizeOf<Native.SecurityAttributes>(), InheritHandle = 1 };
            Check(Native.CreatePipe(out readPipe, out writePipe, ref security, 0));
            Check(Native.SetHandleInformation(writePipe, 1, 0));
            nullOutput = Native.CreateFileW("NUL", 0x40000000, 3, ref security, 3, 0, 0);
            Check(!nullOutput.IsInvalid);
            nuint size = 0;
            Native.InitializeProcThreadAttributeList(0, 2, 0, ref size);
            attributes = Marshal.AllocHGlobal((nint)size);
            Check(Native.InitializeProcThreadAttributeList(attributes, 2, 0, ref size));
            initialized = true;
            jobs = Marshal.AllocHGlobal(IntPtr.Size);
            Marshal.WriteIntPtr(jobs, job.DangerousGetHandle());
            // 프로세스 생성과 Job 소속을 원자적으로 묶어, 생성 직후 본체가 죽는 틈도 막는다.
            Check(Native.UpdateProcThreadAttribute(attributes, 0, 0x2000D, jobs, (nuint)IntPtr.Size, 0, 0));
            var handleCount = dataLock is null ? 2 : 3;
            handles = Marshal.AllocHGlobal(IntPtr.Size * handleCount);
            Marshal.WriteIntPtr(handles, readPipe.DangerousGetHandle());
            Marshal.WriteIntPtr(handles, IntPtr.Size, nullOutput.DangerousGetHandle());
            if (dataLock is not null) Marshal.WriteIntPtr(handles, IntPtr.Size * 2, dataLock.SafeFileHandle.DangerousGetHandle());
            Check(Native.UpdateProcThreadAttribute(attributes, 0, 0x20002, handles, (nuint)(IntPtr.Size * handleCount), 0, 0));
            var info = new Native.StartupInfoEx
            {
                Startup = new Native.StartupInfo
                {
                    Size = Marshal.SizeOf<Native.StartupInfoEx>(),
                    Flags = 0x100,
                    StdInput = readPipe.DangerousGetHandle(),
                    StdOutput = nullOutput.DangerousGetHandle(),
                    StdError = nullOutput.DangerousGetHandle()
                },
                Attributes = attributes
            };
            var variables = new SortedDictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            foreach (DictionaryEntry value in Environment.GetEnvironmentVariables())
                variables[(string)value.Key] = value.Value?.ToString() ?? "";
            foreach (var variable in profile.Environment ?? []) variables[variable.Key] = variable.Value;
            environment = Marshal.StringToHGlobalUni(string.Join('\0', variables.Select(v => $"{v.Key}={v.Value}")) + "\0\0");
            var command = new StringBuilder(string.Join(' ', new[] { profile.Executable }.Concat(profile.Arguments).Select(QuoteArgument)));
            Check(Native.CreateProcessW(profile.Executable, command, 0, 0, true,
                0x00000004 | 0x00080000 | 0x08000000 | 0x00000400,
                environment, profile.WorkingDirectory, ref info, out var created));
            using var nativeProcess = new SafeKernelHandle(created.Process, true);
            thread = new SafeKernelHandle(created.Thread, true);
            process = Process.GetProcessById((int)created.ProcessId);
            input = new StreamWriter(new FileStream(writePipe, FileAccess.Write), new UTF8Encoding(false)) { AutoFlush = true };
            writePipe = null; // StreamWriter가 핸들을 소유한다.
            return new OwnedProcess(job, thread, process, input, dataLock, profile);
        }
        catch
        {
            job?.Dispose();
            thread?.Dispose();
            input?.Dispose();
            process?.Dispose();
            dataLock?.Dispose();
            throw;
        }
        finally
        {
            readPipe?.Dispose();
            writePipe?.Dispose();
            nullOutput?.Dispose();
            if (initialized) Native.DeleteProcThreadAttributeList(attributes);
            if (attributes != 0) Marshal.FreeHGlobal(attributes);
            if (jobs != 0) Marshal.FreeHGlobal(jobs);
            if (handles != 0) Marshal.FreeHGlobal(handles);
            if (environment != 0) Marshal.FreeHGlobal(environment);
        }
    }

    public void Resume()
    {
        if (resumed) throw new InvalidOperationException("Already resumed");
        Check(Native.ResumeThread(thread) != uint.MaxValue);
        resumed = true;
        thread.Dispose();
    }

    public async Task<(int ExitCode, bool Forced)> WaitAsync(CancellationToken cancellation)
    {
        try
        {
            await process.WaitForExitAsync(cancellation);
            return (process.ExitCode, false);
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested)
        {
            try
            {
                if (profile.StopLine is not null && !process.HasExited) input.WriteLine(profile.StopLine);
                input.Dispose();
            }
            catch (IOException) { }
            using var grace = new CancellationTokenSource(profile.GracePeriodMs);
            try
            {
                await process.WaitForExitAsync(grace.Token);
                return (process.ExitCode, false);
            }
            catch (OperationCanceledException)
            {
                job.Dispose();
                using var forced = new CancellationTokenSource(5000);
                await process.WaitForExitAsync(forced.Token);
                return (process.ExitCode, true);
            }
        }
    }

    public static bool Matches(ProcessOwner owner)
    {
        try
        {
            using var candidate = Process.GetProcessById(owner.Pid);
            return candidate.StartTime.ToUniversalTime().Ticks == owner.StartTimeUtcTicks &&
                string.Equals(candidate.MainModule?.FileName, owner.Executable, StringComparison.OrdinalIgnoreCase);
        }
        catch (Exception error) when (error is ArgumentException or InvalidOperationException or Win32Exception) { return false; }
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        job.Dispose(); // 루트가 먼저 종료됐어도 남은 자손을 정리한다.
        thread.Dispose();
        try { input.Dispose(); }
        catch (IOException) { }
        finally { process.Dispose(); dataLock?.Dispose(); }
    }

    public static string QuoteArgument(string value)
    {
        var result = new StringBuilder("\"");
        var slashes = 0;
        foreach (var c in value)
        {
            if (c == '\\') { slashes++; continue; }
            result.Append('\\', c == '"' ? slashes * 2 + 1 : slashes);
            result.Append(c);
            slashes = 0;
        }
        return result.Append('\\', slashes * 2).Append('"').ToString();
    }

    private static void Check(bool success)
    {
        if (!success) throw new Win32Exception(Marshal.GetLastWin32Error());
    }
}

internal sealed class SafeKernelHandle : SafeHandleZeroOrMinusOneIsInvalid
{
    public SafeKernelHandle() : base(true) { }
    public SafeKernelHandle(nint value, bool owns) : base(owns) => SetHandle(value);
    protected override bool ReleaseHandle() => Native.CloseHandle(handle);
}

internal static class Native
{
    [StructLayout(LayoutKind.Sequential)] internal struct SecurityAttributes { public int Length; public nint Descriptor; public int InheritHandle; }
    [StructLayout(LayoutKind.Sequential)]
    internal struct BasicLimit
    {
        public long PerProcessTime, PerJobTime;
        public uint LimitFlags;
        public nuint MinimumWorkingSet, MaximumWorkingSet;
        public uint ActiveProcessLimit;
        public nuint Affinity;
        public uint PriorityClass, SchedulingClass;
    }
    [StructLayout(LayoutKind.Sequential)] internal struct IoCounters { public ulong Read, Write, Other, ReadBytes, WriteBytes, OtherBytes; }
    [StructLayout(LayoutKind.Sequential)]
    internal struct ExtendedLimit
    {
        public BasicLimit Basic; public IoCounters Io;
        public nuint ProcessMemory, JobMemory, PeakProcessMemory, PeakJobMemory;
    }
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    internal struct StartupInfo
    {
        public int Size; public nint Reserved, Desktop, Title;
        public uint X, Y, XSize, YSize, XChars, YChars, Fill, Flags;
        public ushort ShowWindow, ReservedSize; public nint ReservedBytes, StdInput, StdOutput, StdError;
    }
    [StructLayout(LayoutKind.Sequential)] internal struct StartupInfoEx { public StartupInfo Startup; public nint Attributes; }
    [StructLayout(LayoutKind.Sequential)] internal struct ProcessInformation { public nint Process, Thread; public uint ProcessId, ThreadId; }

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)] internal static extern SafeKernelHandle CreateJobObjectW(nint security, string? name);
    [DllImport("kernel32.dll", SetLastError = true)][return: MarshalAs(UnmanagedType.Bool)] internal static extern bool SetInformationJobObject(SafeKernelHandle job, int infoClass, ref ExtendedLimit info, uint size);
    [DllImport("kernel32.dll", SetLastError = true)][return: MarshalAs(UnmanagedType.Bool)] internal static extern bool CreatePipe(out SafeFileHandle read, out SafeFileHandle write, ref SecurityAttributes security, uint size);
    [DllImport("kernel32.dll", SetLastError = true)][return: MarshalAs(UnmanagedType.Bool)] internal static extern bool SetHandleInformation(SafeFileHandle handle, uint mask, uint flags);
    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)] internal static extern SafeFileHandle CreateFileW(string path, uint access, uint share, ref SecurityAttributes security, uint creation, uint flags, nint template);
    [DllImport("kernel32.dll", SetLastError = true)][return: MarshalAs(UnmanagedType.Bool)] internal static extern bool InitializeProcThreadAttributeList(nint list, int count, int flags, ref nuint size);
    [DllImport("kernel32.dll", SetLastError = true)][return: MarshalAs(UnmanagedType.Bool)] internal static extern bool UpdateProcThreadAttribute(nint list, uint flags, nuint attribute, nint value, nuint size, nint previous, nint returned);
    [DllImport("kernel32.dll")] internal static extern void DeleteProcThreadAttributeList(nint list);
    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)][return: MarshalAs(UnmanagedType.Bool)] internal static extern bool CreateProcessW(string application, StringBuilder command, nint processSecurity, nint threadSecurity, [MarshalAs(UnmanagedType.Bool)] bool inherit, uint flags, nint environment, string directory, ref StartupInfoEx startup, out ProcessInformation process);
    [DllImport("kernel32.dll", SetLastError = true)] internal static extern uint ResumeThread(SafeKernelHandle thread);
    [DllImport("kernel32.dll")][return: MarshalAs(UnmanagedType.Bool)] internal static extern bool CloseHandle(nint handle);
}
