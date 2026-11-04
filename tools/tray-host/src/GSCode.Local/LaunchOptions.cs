namespace GSCode.Local;

public sealed record LaunchOptions(HostIdentity Identity, bool Headless, Request Request)
{
    public static LaunchOptions Parse(string[] args)
    {
        Guid? scope = null;
        string? root = null;
        var headless = false;
        Request request = new(1, Guid.NewGuid(), "host.status");
        var seen = new HashSet<string>(StringComparer.Ordinal);
        for (var i = 0; i < args.Length; i++)
        {
            var key = args[i];
            if (!seen.Add(key)) throw new RequestException("invalid_request");
            switch (key)
            {
                case "--headless": headless = true; break;
                case "--test-scope": scope = Guid.Parse(args[++i]); break;
                case "--test-root": root = Path.GetFullPath(args[++i]); break;
                case "--request":
                    var bytes = Convert.FromBase64String(args[++i]);
                    if (bytes.Length > Protocol.MaxBytes) throw new RequestException("invalid_request");
                    request = System.Text.Json.JsonSerializer.Deserialize<Request>(bytes, Protocol.Json)
                        ?? throw new RequestException("invalid_request");
                    break;
                default: throw new RequestException("invalid_request");
            }
        }
        if (scope.HasValue != (root is not null) || (headless && scope is null)) throw new RequestException("invalid_request");
        Protocol.Validate(request);
        return new LaunchOptions(HostIdentity.Current(scope, root), headless, request);
    }
}
