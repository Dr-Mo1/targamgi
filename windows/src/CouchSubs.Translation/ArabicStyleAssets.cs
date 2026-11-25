// SPDX-License-Identifier: AGPL-3.0-only

using CouchSubs.Core;

namespace CouchSubs.Translation;

/// <summary>
/// Arabic fork: loads the register-specific Arabic data files under %LOCALAPPDATA%\CouchSubs for the chosen
/// <see cref="ArabicTranslationStyle"/>. Street uses today's prompt and files unchanged; Clean uses the
/// "-clean" twins and falls back safely when any clean file is missing.
/// </summary>
public sealed record ArabicStyleAssets(
    ArabicTranslationStyle Style,
    string? SystemPrompt,
    IReadOnlyList<KeyValuePair<string, string>> Glossary,
    IReadOnlyDictionary<string, string> Corrections,
    string PacksDirectory,
    string CacheTarget)
{
    public const string StreetGlossaryFile = "glossary-ar.txt";
    public const string CleanGlossaryFile = "glossary-ar-clean.txt";
    public const string StreetCorrectionsFile = "corrections-ar.txt";
    public const string CleanCorrectionsFile = "corrections-ar-clean.txt";
    public const string CleanPromptFile = "arabic-system-prompt-clean.txt";
    public const string StreetCacheTarget = "ar-v3";
    public const string CleanCacheTarget = "ar-clean-v1";

    public static ArabicStyleAssets Load(string dataDirectory, ArabicTranslationStyle style)
    {
        var clean = style == ArabicTranslationStyle.Clean;
        var prompt = clean ? LoadCleanPrompt(dataDirectory) : null;
        var glossary = LoadGlossary(Path.Combine(dataDirectory, clean ? CleanGlossaryFile : StreetGlossaryFile));
        var corrections = LoadCorrections(Path.Combine(dataDirectory, clean ? CleanCorrectionsFile : StreetCorrectionsFile));
        var packsDir = GamePackLibrary.ArabicDirectory(dataDirectory, style);
        var cacheTarget = clean ? CleanCacheTarget : StreetCacheTarget;
        return new ArabicStyleAssets(style, prompt, glossary, corrections, packsDir, cacheTarget);
    }

    public static string LoadCleanPrompt(string dataDirectory)
    {
        try
        {
            var text = File.ReadAllText(Path.Combine(dataDirectory, CleanPromptFile)).Trim();
            return text.Length > 0 ? text : AiRequest.CleanArabicSystemPromptFallback;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            return AiRequest.CleanArabicSystemPromptFallback;
        }
    }

    private static IReadOnlyList<KeyValuePair<string, string>> LoadGlossary(string path)
    {
        try { return AiRequest.ParseGlossary(File.ReadAllText(path)); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { return []; }
    }

    private static IReadOnlyDictionary<string, string> LoadCorrections(string path)
    {
        try { return AiRequest.ParseCorrections(File.ReadAllText(path)); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { return new Dictionary<string, string>(); }
    }
}
