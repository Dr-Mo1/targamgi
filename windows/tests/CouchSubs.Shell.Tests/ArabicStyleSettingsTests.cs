// SPDX-License-Identifier: AGPL-3.0-only

using System.Text;
using System.Text.Json;
using CouchSubs.Core;
using CouchSubs.Core.LgTv;
using CouchSubs.RemotePlay;

namespace CouchSubs.Shell.Tests;

public class ArabicStyleSettingsTests
{
    [Fact]
    public void OldSettingsDefaultToStreetStyle()
    {
        Assert.Equal(ArabicTranslationStyle.Street, new UserSettings().ArabicStyle);
        Assert.Equal(ArabicTranslationStyle.Street, JsonSerializer.Deserialize<UserSettings>("{}")!.ArabicStyle);
    }

    [Theory]
    [InlineData(ArabicTranslationStyle.Street, "Street")]
    [InlineData(ArabicTranslationStyle.Clean, "Clean")]
    public void ArabicStyleSurvivesSettingsJson(ArabicTranslationStyle style, string expectedToken)
    {
        var json = JsonSerializer.Serialize(new UserSettings { ArabicStyle = style });
        Assert.Contains($"\"{expectedToken}\"", json);
        Assert.Equal(style, JsonSerializer.Deserialize<UserSettings>(json)!.ArabicStyle);
    }

    [Fact]
    public void LabelsMatchArabicSpecification()
    {
        Assert.Equal("مصري للشوارع", ArabicTranslationStyle.Street.Label());
        Assert.Equal("فصحى نظيفة زي الأفلام", ArabicTranslationStyle.Clean.Label());
    }

    [Fact]
    public async Task StyleSwitchTakesEffectAtNextStartTranslating()
    {
        var services = new StyleTrackingServices();
        var store = new MemoryStore();
        store.Save(StoreKeys.SetupComplete, true);
        store.Save(StoreKeys.GeminiKey, "fake-key");
        var settingsStore = new MemorySettings();
        settingsStore.Save(new UserSettings
        {
            TargetLanguage = "ar",
            FrameSource = FrameSource.RemotePlayWindow,
            Output = SubtitleOutput.Computer,
            OnlineTranslation = true,
            OnlineEngine = TranslationEngine.Gemini,
            ArabicStyle = ArabicTranslationStyle.Street,
        });

        using var controller = new AppController(services, store, settingsStore, new FakeSleep(), Localizer.ForLanguage("en"), a => a());

        // Start 1: default Street style -> street translator & street pack lookup.
        await controller.StartAsync();
        Assert.Equal([ArabicTranslationStyle.Street], services.RequestedStyles);
        Assert.Equal("street-pack", await TranslateOneFrameAsync(services, controller, "Let's go."));

        // Switch style while running: persisted immediately, but current session stays on Street.
        controller.Settings = controller.Settings with { ArabicStyle = ArabicTranslationStyle.Clean };
        Assert.Equal(ArabicTranslationStyle.Clean, settingsStore.Saved!.ArabicStyle);
        Assert.Single(services.RequestedStyles);
        Assert.Equal("street-pack-2", await TranslateOneFrameAsync(services, controller, "Keep moving."));

        // Next Start translating picks up Clean style -> clean translator & clean pack lookup.
        controller.Stop();
        await controller.StartAsync();
        Assert.Equal([ArabicTranslationStyle.Street, ArabicTranslationStyle.Clean], services.RequestedStyles);
        Assert.Equal("clean-pack", await TranslateOneFrameAsync(services, controller, "Let's go."));

        // If clean packs are missing (null), clean style falls back safely to the AI translator without hitting street packs.
        controller.Stop();
        services.CleanArabicPacks = null;
        await controller.StartAsync();
        Assert.Equal([ArabicTranslationStyle.Street, ArabicTranslationStyle.Clean, ArabicTranslationStyle.Clean], services.RequestedStyles);
        Assert.Equal("ai:Clean:Let's go.", await TranslateOneFrameAsync(services, controller, "Let's go."));
        controller.Stop();
    }

    private static async Task<string> TranslateOneFrameAsync(StyleTrackingServices services, AppController controller, string line)
    {
        services.NextRead = line;
        var done = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        void OnChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
        {
            if (e.PropertyName == nameof(AppController.LastTranslation) && !string.IsNullOrEmpty(controller.LastTranslation))
                done.TrySetResult(controller.LastTranslation);
        }
        controller.PropertyChanged += OnChanged;
        try
        {
            // Vary pixels across the whole frame (including the bottom subtitle crop) so ReadScheduler does not skip it.
            var bytes = new byte[64 * 64 * 4];
            Array.Fill(bytes, (byte)(++services.FrameCounter * 37));
            var frame = new Frame(bytes, 64, 64, 64 * 4);
            services.CurrentStream!.Emit(frame);
            var completed = await Task.WhenAny(done.Task, Task.Delay(2000));
            return completed == done.Task ? await done.Task : controller.LastTranslation;
        }
        finally
        {
            controller.PropertyChanged -= OnChanged;
        }
    }

    private sealed class StyleTrackingServices : IAppServices
    {
        public FakeTranslation Translation { get; } = new();
        ITranslationModel IAppServices.Translation => Translation;

        public List<ArabicTranslationStyle> RequestedStyles { get; } = [];
        public FakeStream? CurrentStream { get; private set; }
        public string NextRead { get; set; } = "";
        public int FrameCounter { get; set; }

        private static GamePackLibrary MakePack(string id, Dictionary<string, string> lines)
        {
            var entries = lines.ToDictionary(pair => PackKey.Key(pair.Key)!, pair => pair.Value);
            var json = JsonSerializer.Serialize(new Dictionary<string, object>
            {
                ["format"] = 2,
                ["id"] = id,
                ["title"] = "GTA VI",
                ["entries"] = entries,
            });
            return new GamePackLibrary(() => [(id + ".json", Encoding.UTF8.GetBytes(json))], null);
        }

        public GamePackLibrary? ArabicPacks { get; set; } = MakePack("gta-street", new()
        {
            ["Let's go."] = "street-pack",
            ["Keep moving."] = "street-pack-2",
        });
        public GamePackLibrary? CleanArabicPacks { get; set; } = MakePack("gta-clean", new()
        {
            ["Let's go."] = "clean-pack",
            ["Keep moving."] = "clean-pack-2",
        });

        public PackMatch? FindInArabicPacks(string text) =>
            ArabicPacks?.Find(text) is { } hit ? new PackMatch(hit, []) : null;

        public PackMatch? FindInCleanArabicPacks(string text) =>
            CleanArabicPacks?.Find(text) is { } hit ? new PackMatch(hit, []) : null;

        public ITextTranslator? MakeAiTranslator(AiProvider provider, string key, string model, ITextTranslator? fallback, Func<string?>? game,
                                                 string? instruction, bool paidTier, ArabicTranslationStyle arabicStyle)
        {
            RequestedStyles.Add(arabicStyle);
            return new StyleEchoTranslator(arabicStyle);
        }

        public ITextReader? MakeReader(string language) => new FakeReader(() => Reading.FromText(NextRead));
        public IStreamSession MakeWindowStream(RemotePlayApp app) => CurrentStream = new FakeStream();
        public IStreamSession MakeStream(RegisteredConsole console, byte[] accountId, string? loginPasscode) => CurrentStream = new FakeStream();
        public Task<IReadOnlyList<ConsoleInfo>> DiscoverConsolesAsync() => Task.FromResult<IReadOnlyList<ConsoleInfo>>([]);
        public Task<byte[]> AccountIdFromRedirectAsync(Uri redirect) => Task.FromResult(new byte[8]);
        public Task<RegisteredConsole> RegisterAsync(string host, byte[] accountId, uint pin) => throw new NotImplementedException();
        public Task<IReadOnlyList<LgTv>> DiscoverTvsAsync() => Task.FromResult<IReadOnlyList<LgTv>>([]);
        public Task<TvPairing> PairTvAsync(LgTv tv, string? key, string server, string accessKey) => throw new NotImplementedException();
        public IKeeper MakeKeeper(LgTv tv, string? key, IReadOnlyDictionary<string, string> parameters, Func<bool> appConnected, Action<LgTv> onMoved,
                                  Action<string> onKey, Func<int?>? consolePort = null, Action<TvOpenProblem?>? onOpenResult = null) => new FakeKeeper();
        public Task<bool> IsDevModeOnAsync(string host) => Task.FromResult(false);
        public Task<string> FetchDevKeyAsync(string host, string passphrase) => throw new NotImplementedException();
        public Task<string?> InstalledTvAppVersionAsync(string host, string devKey) => Task.FromResult<string?>(null);
        public Task InstallTvAppAsync(string host, string devKey) => Task.CompletedTask;
        public Task<int?> RenewDevSessionAsync(string host, string devKey) => Task.FromResult<int?>(null);
        public string? BundledTvAppVersion => null;
        public BundledTvApp? BundledApp(TvBrand brand) => null;
        public Task<bool> IsSamsungDevModeOnAsync(string host) => Task.FromResult(false);
        public Task<(string Version, bool Installed)> InstallSamsungAppAsync(string host, BundledTvApp app, bool openIfInstalled, Action<TvInstallEvent> onEvent) =>
            throw new NotImplementedException();
        public Task<bool> IsAndroidDebugOnAsync(string host) => Task.FromResult(false);
        public Task<IReadOnlyList<string>> ScanAndroidTvsAsync() => Task.FromResult<IReadOnlyList<string>>([]);
        public Task<string> InstallAndroidAppAsync(string host, BundledTvApp app, bool openIfInstalled, Action<TvInstallEvent> onEvent) =>
            throw new NotImplementedException();

        private sealed class StyleEchoTranslator(ArabicTranslationStyle style) : ITextTranslator
        {
            public Task<string> TranslateAsync(string text, CancellationToken cancellationToken = default) =>
                Task.FromResult($"ai:{style}:{text}");
        }
    }
}
