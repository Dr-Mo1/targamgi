// SPDX-License-Identifier: AGPL-3.0-only

using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using CouchSubs.Core;
using CouchSubs.Translation;

namespace CouchSubs.Translation.Tests;

public class ArabicStyleTests
{
    private sealed class CapturingHandler(Func<HttpRequestMessage, string, HttpResponseMessage>? respond = null) : HttpMessageHandler
    {
        public List<(HttpRequestMessage Request, string Body)> Requests { get; } = [];

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var body = request.Content is null ? "" : await request.Content.ReadAsStringAsync(cancellationToken);
            Requests.Add((request, body));
            if (respond is not null) return respond(request, body);
            var json = JsonNode.Parse(body)!;
            var user = json["contents"]![0]!["parts"]![0]!["text"]!.GetValue<string>();
            var arrayText = user[(user.LastIndexOf('\n') + 1)..];
            var inputs = JsonNode.Parse(arrayText)!.AsArray().Select(n => n!.GetValue<string>()).ToArray();
            var reply = new JsonArray([.. inputs.Select(line => (JsonNode?)JsonValue.Create("[ar] " + line))]).ToJsonString();
            var responseBody = new JsonObject
            {
                ["candidates"] = new JsonArray(new JsonObject
                {
                    ["content"] = new JsonObject { ["parts"] = new JsonArray(new JsonObject { ["text"] = reply }) },
                    ["finishReason"] = "STOP",
                }),
            }.ToJsonString();
            return new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = new StringContent(responseBody, Encoding.UTF8, "application/json"),
            };
        }
    }

    private static string MakeTempDir()
    {
        var dir = Path.Combine(Path.GetTempPath(), "couchsubs-clean-style-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        return dir;
    }

    private static void WritePack(string folder, string fileName, string english, string translation)
    {
        Directory.CreateDirectory(folder);
        var key = PackKey.Key(english)!;
        var json = JsonSerializer.Serialize(new Dictionary<string, object>
        {
            ["format"] = 2,
            ["id"] = Path.GetFileNameWithoutExtension(fileName),
            ["title"] = "GTA VI",
            ["entries"] = new Dictionary<string, string> { [key] = translation },
        });
        File.WriteAllText(Path.Combine(folder, fileName), json);
    }

    [Fact]
    public async Task CleanStyleLoadsCleanFilesAndKeepsNonRegisterParts()
    {
        var dir = MakeTempDir();
        try
        {
            File.WriteAllText(Path.Combine(dir, "glossary-ar.txt"), "lay low = نختفي يا سطى\n");
            File.WriteAllText(Path.Combine(dir, "corrections-ar.txt"), "Watch out! = حاسب يا سطى!\n");
            WritePack(Path.Combine(dir, "packs-ar"), "gta-6.json", "Let's go.", "يلا بينا.");

            const string customCleanPrompt = "Translate into pure, polite Modern Standard Arabic for cinema subtitles.";
            File.WriteAllText(Path.Combine(dir, "arabic-system-prompt-clean.txt"), customCleanPrompt + "\n");
            File.WriteAllText(Path.Combine(dir, "glossary-ar-clean.txt"), "lay low = نختفي لفترة\n");
            File.WriteAllText(Path.Combine(dir, "corrections-ar-clean.txt"), "Watch out! = انتبه!\n");
            WritePack(Path.Combine(dir, "packs-ar-clean"), "gta-6.json", "Let's go.", "هيا بنا.");

            var assets = ArabicStyleAssets.Load(dir, ArabicTranslationStyle.Clean);
            Assert.Equal(ArabicTranslationStyle.Clean, assets.Style);
            Assert.Equal(customCleanPrompt, assets.SystemPrompt);
            Assert.Equal(ArabicStyleAssets.CleanCacheTarget, assets.CacheTarget);
            Assert.Equal(Path.Combine(dir, "packs-ar-clean"), assets.PacksDirectory);

            var singleGlossary = Assert.Single(assets.Glossary);
            Assert.Equal("lay low", singleGlossary.Key);
            Assert.Equal("نختفي لفترة", singleGlossary.Value);

            var cleanPacks = new GamePackLibrary(() => [], assets.PacksDirectory);
            Assert.Equal("هيا بنا.", PackLookup.Match(cleanPacks, "Let's go.")?.Text);

            var handler = new CapturingHandler();
            var translator = new AiTranslator(
                AiProvider.Gemini, "test-key", null, null, new HttpClient(handler),
                budget: new RequestBudget(1000), instruction: "Keep lines brief.", target: "ar",
                glossary: assets.Glossary, corrections: assets.Corrections, systemPrompt: assets.SystemPrompt);
            translator.NoteSpeaker("Lucia");

            // Clean correction wins without calling the API (and never uses street correction).
            Assert.Equal("انتبه!", await translator.TranslateAsync("Watch out!"));
            Assert.Empty(handler.Requests);

            // Regular line sends the clean prompt + extra instruction and keeps names, glossary hints, and reply format.
            await translator.TranslateAsync("Lucia, we need to lay low.");
            Assert.Single(handler.Requests);
            var json = JsonNode.Parse(handler.Requests[0].Body)!;
            var system = json["systemInstruction"]!["parts"]![0]!["text"]!.GetValue<string>();
            var user = json["contents"]![0]!["parts"]![0]!["text"]!.GetValue<string>();

            Assert.Equal(customCleanPrompt + "\n\nKeep lines brief.", system);
            Assert.Contains("Character names (write them in Arabic letters", user);
            Assert.Contains("Lucia", user);
            Assert.Contains("\"lay low\" = \"نختفي لفترة\"", user);
            Assert.DoesNotContain("يا سطى", user);
            Assert.Contains("Reply with only a JSON array of 1 Arabic strings in the same order.", user);

            // Screen translation (TranslateAllAsync) also uses the clean system prompt.
            await translator.TranslateAllAsync(["Stay calm."]);
            Assert.Equal(2, handler.Requests.Count);
            var screenSystem = JsonNode.Parse(handler.Requests[1].Body)!["systemInstruction"]!["parts"]![0]!["text"]!.GetValue<string>();
            Assert.Equal(customCleanPrompt + "\n\nKeep lines brief.", screenSystem);
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public async Task MissingCleanFilesFallBackSafelyWithoutLeakingStreetData()
    {
        var dir = MakeTempDir();
        try
        {
            // Only street files exist; none of the "-clean" twins exist.
            File.WriteAllText(Path.Combine(dir, "glossary-ar.txt"), "lay low = نختفي يا سطى\n");
            File.WriteAllText(Path.Combine(dir, "corrections-ar.txt"), "Watch out! = حاسب يا سطى!\n");
            WritePack(Path.Combine(dir, "packs-ar"), "gta-6.json", "Let's go.", "يلا بينا.");

            var assets = ArabicStyleAssets.Load(dir, ArabicTranslationStyle.Clean);
            Assert.Equal(AiRequest.CleanArabicSystemPromptFallback, assets.SystemPrompt);
            Assert.Empty(assets.Glossary);
            Assert.Empty(assets.Corrections);

            var cleanPacks = new GamePackLibrary(() => [], assets.PacksDirectory);
            Assert.Empty(cleanPacks.Packs);
            Assert.Null(PackLookup.Match(cleanPacks, "Let's go."));

            var handler = new CapturingHandler();
            var translator = new AiTranslator(
                AiProvider.Gemini, "test-key", null, null, new HttpClient(handler),
                budget: new RequestBudget(1000), target: "ar",
                glossary: assets.Glossary, corrections: assets.Corrections, systemPrompt: assets.SystemPrompt);
            translator.NoteSpeaker("Jason");

            // Missing clean corrections does not fall back to street corrections; it calls the engine with fallback prompt.
            var translated = await translator.TranslateAsync("Watch out, Jason!");
            Assert.Equal("[ar] Watch out, Jason!", translated);
            Assert.Single(handler.Requests);
            var json = JsonNode.Parse(handler.Requests[0].Body)!;
            Assert.Equal(AiRequest.CleanArabicSystemPromptFallback,
                json["systemInstruction"]!["parts"]![0]!["text"]!.GetValue<string>());
            var user = json["contents"]![0]!["parts"]![0]!["text"]!.GetValue<string>();
            Assert.Contains("Jason", user);
            Assert.DoesNotContain("Slang and idioms", user);
            Assert.Contains("Reply with only a JSON array of 1 Arabic strings in the same order.", user);

            // Whitespace-only clean prompt file also falls back safely.
            File.WriteAllText(Path.Combine(dir, "arabic-system-prompt-clean.txt"), "   \r\n  ");
            Assert.Equal(AiRequest.CleanArabicSystemPromptFallback, ArabicStyleAssets.LoadCleanPrompt(dir));
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public async Task DefaultStreetStyleOutputIsUnchangedAndCacheIsSeparatedFromClean()
    {
        var dir = MakeTempDir();
        try
        {
            File.WriteAllText(Path.Combine(dir, "glossary-ar.txt"), "lay low = نختفي يا سطى\n");
            File.WriteAllText(Path.Combine(dir, "corrections-ar.txt"), "Watch out! = حاسب يا سطى!\n");
            WritePack(Path.Combine(dir, "packs-ar"), "gta-6.json", "Let's go.", "يلا بينا.");

            File.WriteAllText(Path.Combine(dir, "arabic-system-prompt-clean.txt"), "Clean MSA only.");
            File.WriteAllText(Path.Combine(dir, "glossary-ar-clean.txt"), "lay low = نختفي لفترة\n");
            File.WriteAllText(Path.Combine(dir, "corrections-ar-clean.txt"), "Watch out! = انتبه!\n");
            WritePack(Path.Combine(dir, "packs-ar-clean"), "gta-6.json", "Let's go.", "هيا بنا.");

            var street = ArabicStyleAssets.Load(dir, ArabicTranslationStyle.Street);
            var clean = ArabicStyleAssets.Load(dir, ArabicTranslationStyle.Clean);

            Assert.Null(street.SystemPrompt);
            Assert.Equal(AiRequest.ArabicSystemPrompt, AiRequest.SystemPromptWith(null, "ar", street.SystemPrompt));
            Assert.Equal(ArabicStyleAssets.StreetCacheTarget, street.CacheTarget);
            Assert.NotEqual(street.CacheTarget, clean.CacheTarget);
            Assert.Equal("نختفي يا سطى", Assert.Single(street.Glossary).Value);
            Assert.Equal("حاسب يا سطى!", street.Corrections[PackKey.Canon("Watch out!")]);

            var streetPacks = new GamePackLibrary(() => [], street.PacksDirectory);
            Assert.Equal("يلا بينا.", PackLookup.Match(streetPacks, "Let's go.")?.Text);

            // Even if both translators share one in-memory TranslationCache, Street and Clean do not collide.
            var sharedCache = new TranslationCache();
            var handler = new CapturingHandler();
            var streetTranslator = new AiTranslator(
                AiProvider.Gemini, "test-key", null, null, new HttpClient(handler),
                cache: sharedCache, budget: new RequestBudget(1000), target: "ar",
                glossary: street.Glossary, corrections: street.Corrections, systemPrompt: street.SystemPrompt);
            var cleanTranslator = new AiTranslator(
                AiProvider.Gemini, "test-key", null, null, new HttpClient(handler),
                cache: sharedCache, budget: new RequestBudget(1000), target: "ar",
                glossary: clean.Glossary, corrections: clean.Corrections, systemPrompt: clean.SystemPrompt);

            await streetTranslator.TranslateAsync("We need to lay low.");
            await cleanTranslator.TranslateAsync("We need to lay low.");

            Assert.Equal(2, handler.Requests.Count);
            var streetJson = JsonNode.Parse(handler.Requests[0].Body)!;
            var cleanJson = JsonNode.Parse(handler.Requests[1].Body)!;
            Assert.Equal(AiRequest.ArabicSystemPrompt, streetJson["systemInstruction"]!["parts"]![0]!["text"]!.GetValue<string>());
            Assert.Contains("\"lay low\" = \"نختفي يا سطى\"", streetJson["contents"]![0]!["parts"]![0]!["text"]!.GetValue<string>());
            Assert.Equal("Clean MSA only.", cleanJson["systemInstruction"]!["parts"]![0]!["text"]!.GetValue<string>());
            Assert.Contains("\"lay low\" = \"نختفي لفترة\"", cleanJson["contents"]![0]!["parts"]![0]!["text"]!.GetValue<string>());
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }
}
