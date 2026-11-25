// SPDX-License-Identifier: AGPL-3.0-only

using System.Text.Json.Serialization;

namespace CouchSubs.Core;

/// <summary>
/// Arabic fork: translation register for Arabic subtitles.
/// <see cref="Street"/> is the default (today's Egyptian/MSA mix);
/// <see cref="Clean"/> is pure Modern Standard Arabic like cinema subtitles (no swearing, insults, crude words, or Egyptian colloquial).
/// </summary>
[JsonConverter(typeof(JsonStringEnumConverter<ArabicTranslationStyle>))]
public enum ArabicTranslationStyle
{
    Street,
    Clean,
}

public static class ArabicTranslationStyles
{
    public const string StreetLabel = "مصري للشوارع";
    public const string CleanLabel = "فصحى نظيفة زي الأفلام";

    public static string Label(this ArabicTranslationStyle style) =>
        style == ArabicTranslationStyle.Clean ? CleanLabel : StreetLabel;
}
