using PipelogiqSDK.Agent.Models;
using PipelogiqSDK.Agent.Services;
using PipelogiqSDK.Redis;
using PipelogiqSDK.Postgres;
using StackExchange.Redis;

string Env(string key) => Environment.GetEnvironmentVariable(key) ?? throw new InvalidOperationException($"Missing {key}");
var prefix = Env("PIPELOGIQ_CROSS_LANGUAGE_PREFIX");
if (!prefix.StartsWith("java-net-interop-", StringComparison.Ordinal)) throw new InvalidOperationException("Unsafe test prefix");
using var redis = await ConnectionMultiplexer.ConnectAsync(Env("PIPELOGIQ_TEST_REDIS"));
var redisSessions = new RedisAgentSessionStore(redis, TimeSpan.FromMinutes(10), prefix);
var redisMemory = new RedisAgentMemoryStore(redis, TimeSpan.FromMinutes(10), prefix);
var pgSessions = new PostgresAgentSessionStore(Env("PIPELOGIQ_TEST_POSTGRES"), TimeSpan.FromMinutes(10), prefix);
var pgMemory = new PostgresAgentMemoryStore(Env("PIPELOGIQ_TEST_POSTGRES"), prefix);
await pgSessions.EnsureSchemaAsync(); await pgMemory.EnsureSchemaAsync();
var pairs = new (string Name, IAgentSessionStore Sessions, IAgentMemoryStore Memory)[] {
    ("redis", redisSessions, redisMemory), ("postgres", pgSessions, pgMemory) };
var phase = args.Single();
foreach (var (name, sessions, memory) in pairs) {
    if (phase == "write") {
        await sessions.SaveAsync("net", [new() { Type="user", Content="from .NET: судно 🚢" }, new() { Type="approval", ToolName="reserve", Approved=false }]);
        await memory.StoreAsync(new() { Id="net-entry", SessionId="net", Category="fact", Content="blue .NET ship 🚢", StoredAt=DateTimeOffset.Parse("2026-09-16T00:00:00.1234567Z") });
        Console.WriteLine($"{name}: .NET fixtures written");
    } else if (phase == "verify") {
        var history = await sessions.LoadAsync("java") ?? throw new Exception($"{name}: Java session missing");
        if (history.Count != 2 || history[0].Type != "assistant" || history[0].Content != "from Java: судно 🚢" || history[1].Approved != true || history[1].ToolName != "reserve") throw new Exception($"{name}: Java session incompatible");
        var entries = await memory.RecallAsync("java", "blue ship", 5);
        if (entries.Count != 1 || entries[0].Id != "java-entry" || entries[0].Category != "fact" || entries[0].Content != "blue Java ship 🚢" || entries[0].RelevanceScore != 1 || entries[0].StoredAt.Year != 2026) throw new Exception($"{name}: Java memory incompatible");
        Console.WriteLine($"{name}: .NET read and verified Java session + memory");
    } else if (phase == "cleanup") {
        foreach (var session in new[] { "net", "java" }) { await sessions.ClearAsync(session); await memory.ClearSessionAsync(session); }
        Console.WriteLine($"{name}: only this run's fixture keys removed");
    } else throw new InvalidOperationException("Unknown interop phase");
}
