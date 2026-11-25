// SPDX-License-Identifier: AGPL-3.0-only

using CouchSubs.Core;

namespace CouchSubs.Core.Tests;

/// <summary>Alanda altyazının yanında menü, köşe göstergesi ve kumanda ipucu da okunur (Mac: SubtitleBlockTests).</summary>
public class SubtitleBlockTests
{
    private static readonly TextBox Area = new(0, 0.6, 1, 1);

    private static TextLine Line(string text, double left, double top, double right, double height = 0.07) =>
        new(text, new TextBox(left, top, right, top + height));

    [Fact]
    public void MenuAndCornerTextAreNotSubtitles()
    {
        string[] items = ["MAP", "HELP", "PROGRESS", "PLAYER", "STORY", "ONLINE", "SOCIAL CLUB", "SETTINGS"];
        var menu = items.Select((item, i) => Line(item, 0.05, 0.05 + (i * 0.1), 0.05 + (item.Length * 0.015)));
        var reading = new Reading([.. menu, Line("PHOTO MODE", 0.85, 0.9, 0.97)]);
        Assert.Empty(reading.SubtitleBlock(Area).Lines);
    }

    [Fact]
    public void CenteredSubtitleIsKeptWithoutCornerGauge()
    {
        var reading = new Reading([
            Line("We'll lose these tracks if we don't hurry.", 0.25, 0.7, 0.75),
            Line("9", 0.02, 0.7, 0.04),
            Line("PHOTO MODE", 0.85, 0.9, 0.97),
        ]);
        var block = reading.SubtitleBlock(Area);
        Assert.Equal("We'll lose these tracks if we don't hurry.", block.Text);
        Assert.Equal(new TextBox(0.25, 0.7, 0.75, 0.77), block.Box!.Value with { Bottom = Math.Round(block.Box!.Value.Bottom, 2) });
    }

    [Fact]
    public void TwoLineSubtitleStaysTogether()
    {
        var reading = new Reading([
            Line("Mac and John... they were both shot.", 0.3, 0.6, 0.7),
            Line("We need to move.", 0.4, 0.68, 0.6),
        ]);
        Assert.Equal("Mac and John... they were both shot.\nWe need to move.", reading.SubtitleBlock(Area).Text);
    }

    /// W2 (GTA 6 spor salonu kartı): "Strength" etiketi ve altında yazılmakta olan yarım satır ("You need") tek altyazı
    /// olarak okunuyordu; ≤3 sözcüklü alt satır "devam" sayıldığı için yazı boyu hiç karşılaştırılmıyordu. Etiket başka
    /// boydaysa ayrı bloktur, altyazı yalnız alttaki yazıdır.
    [Theory]
    [InlineData("Strength", "You need")]
    [InlineData("Workout", "Time to re")]
    [InlineData("Cardio Wo", "Workout v")]
    public void LabelOfAnotherSizeIsNotJoinedToTheHalfLineBelow(string label, string typed)
    {
        var reading = new Reading([Line(label, 0.42, 0.45, 0.58, height: 0.18), Line(typed, 0.43, 0.65, 0.57, height: 0.10)]);
        Assert.Equal(typed, reading.SubtitleBlock(Area).Text);
    }

    /// Aynı boydaki iki satır eskisi gibi birleşir (bu kural yalnız boyu belirgin farklı etiketi ayırır).
    [Fact]
    public void ShortLinesOfTheSameSizeStayTogether()
    {
        var reading = new Reading([Line("Strength", 0.42, 0.6, 0.58, height: 0.1), Line("You need", 0.43, 0.7, 0.57, height: 0.1)]);
        Assert.Equal("Strength\nYou need", reading.SubtitleBlock(Area).Text);
    }

    /// Büyük harfle başlamayan alt satır etiketin altındaki yazı değil, cümlenin devamıdır: boy farkı yine ayırmaz (#715).
    [Fact]
    public void LowercaseTailOfAShortLineStaysJoinedEvenWhenSmaller()
    {
        var reading = new Reading([Line("Come on", 0.42, 0.6, 0.58, height: 0.1), Line("now.", 0.46, 0.7, 0.54, height: 0.07)]);
        Assert.Equal("Come on\nnow.", reading.SubtitleBlock(Area).Text);
    }

    [Fact]
    public void LeftAlignedSentenceIsStillRead()
    {
        var reading = new Reading([Line("Mafioso: We're worried about this one.", 0.05, 0.8, 0.5)]);
        Assert.Equal("Mafioso: We're worried about this one.", reading.SubtitleBlock(Area).Text);
    }

    [Fact]
    public void LinesWithoutPlaceAreUntouched()
    {
        var reading = Reading.FromText("MAP\nHELP");
        Assert.Same(reading, reading.SubtitleBlock(Area));
    }

    [Theory]
    [InlineData("PHOTO MODE L1 + R1", true)]
    [InlineData("PHOTO MODE [L1] + [R3]", true)]
    [InlineData("Hand me the L1.", false)]
    [InlineData("PHOTO STUDIO fi)", true)]  // Arabic fork: the button icon read as "fi)"
    [InlineData("Talk to me (ok)", false)]
    public void ButtonAtTheEndIsAPrompt(string line, bool prompt) => Assert.Equal(prompt, ButtonPrompts.IsPrompt(line));

    /// <summary>GTA 6: tuş simgesi okunmamış ya da harf/simge kalıntısına dönüşmüş ipuçları (havuzdaki gerçek satırlar).</summary>
    [Theory]
    [InlineData("Press to threaten the teller", true)]
    [InlineData("Press  to open the map", true)]
    [InlineData("Use to select your binoculars", true)]
    [InlineData("Hold to open your loadout", true)]
    [InlineData("Press @ to open the map", true)]
    [InlineData("Press D to greet Joey", true)]
    [InlineData("Hold I LI to open your loadout", true)]
    [InlineData("Press RE to go back to your weapons and equipment", true)]
    [InlineData("Press (9 0 to stop focusing", true)]
    [InlineData("Release 2 and R2 to breathe out", true)]
    [InlineData("Hold + to look at Joey", true)]
    [InlineData("Press [RB] to take cover", true)]
    [InlineData("Use ⓁⓇ to steer the boat", true)]
    [InlineData("Hold △ to enter", true)]
    [InlineData("Press © to call Lucia", true)]
    [InlineData("PRESS to VAULT over obstacles", true)]
    [InlineData("Press to heal.", true)]
    [InlineData("Release Li To Use", true)]
    [InlineData("Use i to follow Dutch", true)]
    [InlineData("0 0 00 0 Press • to open the index", true)]
    [InlineData("Press the button, Jason!", false)]
    [InlineData("Hold on to something.", false)]
    [InlineData("HOLD ON TO IT", false)]
    [InlineData("Use it to open the door.", false)]
    [InlineData("Hold up, Floyd. I'm coming down there.", false)]
    [InlineData("Use a rope to climb down.", false)]
    [InlineData("Hold to your course, men.", false)]
    [InlineData("Jason: Press to the left", false)]
    [InlineData("Use me to get inside.", false)]
    [InlineData("\"Press to the wall,\" he said", false)]
    [InlineData("Hold to it", false)]
    [InlineData("Hold on, Momma Bear!", false)]
    [InlineData("Press on, we're almost there.", false)]
    public void PromptWithUnreadIconIsAPrompt(string line, bool prompt) => Assert.Equal(prompt, ButtonPrompts.IsPrompt(line));

    [Theory]
    [InlineData("9? We'll lose these tracks.", "We'll lose these tracks.")]
    [InlineData("100. Mac and John...", "Mac and John...")]
    [InlineData("23m CESARE: It's here! Shoot him!", "CESARE: It's here! Shoot him!")]
    [InlineData("100 men came", "100 men came")]
    public void GaugeNumberStuckToLineIsDropped(string line, string clean) => Assert.Equal(clean, OcrNoise.Clean(line));

    /// <summary>GTA 6 (#404): etkileşim ve ekipman yazıları tek başına okununca altyazı sayılmaz.</summary>
    [Theory]
    [InlineData("TAKE AMMO PACK (0/3)")]
    [InlineData("SIT")]
    [InlineData("CLOSE")]
    [InlineData("FRESHEN UP")]
    [InlineData("• ADD TO TRUNK")]
    [InlineData("> REMOVE FROM TRUNK")]
    [InlineData("D STASH")]
    [InlineData("A TURN ON")]
    [InlineData("BEAST")]
    [InlineData("BENCH PRESS")]
    [InlineData("TAKE AMMO PACK (013) TAKE EXP.")]  // Arabic fork: two labels read as one line
    public void ActionLabelIsNotASubtitle(string label)
    {
        Assert.True(ButtonPrompts.IsActionLabel(label));
        Assert.Empty(new Reading([Line(label, 0.4, 0.8, 0.6)]).SubtitleBlock(Area).Lines);
        Assert.Empty(Reading.FromText(label).SubtitleBlock(Area).Lines);
    }

    /// <summary>Kısa gerçek konuşma ve görev yazısı kalır.</summary>
    [Theory]
    [InlineData("Yes.")]
    [InlineData("Okay.")]
    [InlineData("Why?")]
    [InlineData("OKAY.")]
    [InlineData("WHAT?")]
    [InlineData("Talk to Andy")]
    [InlineData("EXCLUSIVE: LEONIDA'S TOP SPOTS FOR A DECENT CATCH")]
    [InlineData("はい")]
    public void ShortSpeechIsKept(string speech)
    {
        Assert.False(ButtonPrompts.IsActionLabel(speech));
        Assert.Equal(speech, new Reading([Line(speech, 0.4, 0.8, 0.6)]).SubtitleBlock(Area).Text);
    }

    [Fact]
    public void ActionLabelBelowSubtitleDoesNotHideIt()
    {
        var reading = new Reading([
            Line("Hey. Looking for Andy.", 0.35, 0.7, 0.65),
            Line("TAKE AMMO PACK (0/3)", 0.42, 0.9, 0.58),
        ]);
        Assert.Equal("Hey. Looking for Andy.", reading.SubtitleBlock(Area).Text);
    }

    [Fact]
    public void WrappedAllCapsSubtitleStaysTogether()
    {
        var reading = new Reading([Line("I TOLD YOU", 0.42, 0.7, 0.58), Line("NOT TO GO THERE.", 0.4, 0.78, 0.6)]);
        Assert.Equal("I TOLD YOU\nNOT TO GO THERE.", reading.SubtitleBlock(Area).Text);
    }
}
