using System.Text.Json;

namespace GSCode.Local;

// 이 파일은 로컬 사용자/설치기가 관리한다. 브라우저나 IPC 요청에서 명령을 받지 않는다.
public sealed record RunProfile(string ProjectId, string ProfileId, string Executable, string WorkingDirectory,
    string[] Arguments, Dictionary<string, string>? Environment = null, string? StopLine = null,
    int GracePeriodMs = 3000, int TimeoutSeconds = 0, string? DataDirectory = null);

public sealed class Profiles(string path)
{
    public RunProfile Find(string projectId, string profileId)
    {
        if (!File.Exists(path)) throw new RequestException("profile_missing");
        if (new FileInfo(path).Length > 1024 * 1024) throw new RequestException("invalid_profile");
        RunProfile[] profiles;
        try
        {
            profiles = JsonSerializer.Deserialize<RunProfile[]>(File.ReadAllBytes(path), Protocol.Json)
                ?? throw new RequestException("invalid_profile");
        }
        catch (JsonException) { throw new RequestException("invalid_profile"); }
        if (profiles.Any(p => p is null)) throw new RequestException("invalid_profile");
        if (profiles.GroupBy(p => (p.ProjectId, p.ProfileId)).Any(g => g.Count() != 1)) throw new RequestException("invalid_profile");
        var profile = profiles.SingleOrDefault(p => p.ProjectId == projectId && p.ProfileId == profileId)
            ?? throw new RequestException("profile_missing");
        if (string.IsNullOrEmpty(profile.Executable) || !Path.IsPathFullyQualified(profile.Executable) || !File.Exists(profile.Executable) ||
            !profile.Executable.EndsWith(".exe", StringComparison.OrdinalIgnoreCase) ||
            string.IsNullOrEmpty(profile.WorkingDirectory) || !Path.IsPathFullyQualified(profile.WorkingDirectory) || !Directory.Exists(profile.WorkingDirectory) ||
            profile.Arguments is null || profile.Arguments.Any(a => a is null || a.Contains('\0')) ||
            profile.GracePeriodMs is < 100 or > 5000 || profile.TimeoutSeconds is < 0 or > 86400 ||
            (profile.StopLine?.Length ?? 0) > 256 || (profile.StopLine?.IndexOfAny(['\r', '\n', '\0']) ?? -1) >= 0 ||
            (profile.DataDirectory is not null && (!Path.IsPathFullyQualified(profile.DataDirectory) || !Directory.Exists(profile.DataDirectory))))
            throw new RequestException("invalid_profile");
        if (profile.Environment?.Any(p => string.IsNullOrWhiteSpace(p.Key) || p.Key.IndexOfAny(['=', '\0']) >= 0 || p.Value is null || p.Value.Contains('\0')) == true)
            throw new RequestException("invalid_profile");
        return profile;
    }
}
