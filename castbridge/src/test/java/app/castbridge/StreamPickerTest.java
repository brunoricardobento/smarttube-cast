package app.castbridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class StreamPickerTest {
    private static StreamCandidate video(String itag, String mime, int height, int fps, long bitrate) {
        StreamCandidate c = new StreamCandidate();
        c.url = "https://example.invalid/" + itag;
        c.itag = itag;
        c.mimeType = mime;
        c.width = height * 16 / 9;
        c.height = height;
        c.fps = fps;
        c.bitrate = bitrate;
        c.initStart = 0;
        c.initEnd = 700;
        c.indexStart = 701;
        c.indexEnd = 2000;
        c.contentLength = 100_000_000L;
        return c;
    }

    @Test
    public void singleFileIgnoresTheAdaptivePair() {
        StreamCandidate single = video("18", "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"", 360, 30, 500_000);
        StreamPicker.Selection s = StreamPicker.pickSingle(java.util.Collections.singletonList(single));
        assertEquals(false, s.isAdaptive());
        assertEquals("360p H.264", s.label());
        assertEquals(true, StreamPicker.pickSingle(null).isEmpty());
    }

    private static StreamCandidate aac() {
        StreamCandidate c = video("140", "audio/mp4; codecs=\"mp4a.40.2\"", 0, 0, 128_000);
        c.width = 0;
        return c;
    }

    private static List<StreamCandidate> youtubeLike() {
        return new ArrayList<>(Arrays.asList(
                video("137", "video/mp4; codecs=\"avc1.640028\"", 1080, 30, 4_000_000),
                video("299", "video/mp4; codecs=\"avc1.64002a\"", 1080, 60, 6_000_000),
                video("136", "video/mp4; codecs=\"avc1.4d401f\"", 720, 30, 2_000_000),
                video("313", "video/webm; codecs=\"vp9\"", 2160, 30, 18_000_000),
                video("315", "video/webm; codecs=\"vp9\"", 2160, 60, 25_000_000),
                video("337", "video/webm; codecs=\"vp09.02.51.10.01.09.16.09.00\"", 2160, 60, 30_000_000),
                video("271", "video/webm; codecs=\"vp9\"", 1440, 30, 9_000_000),
                video("401", "video/mp4; codecs=\"av01.0.12M.08\"", 2160, 60, 20_000_000),
                aac()));
    }

    @Test
    public void builtInIsH264At1080p30() {
        StreamPicker.Selection s = StreamPicker.pick(youtubeLike(), null);
        assertEquals("137", s.video.itag);
        assertEquals("140", s.audio.itag);
        assertFalse(s.needsDash());
        assertEquals("1080p30 H.264 + AAC", s.label());
    }

    @Test
    public void originalAudioWinsOverAutoDubWithoutXtags() {
        StreamCandidate dub = aac();
        dub.url = "https://example.invalid/dub";
        dub.audioTrackId = "en.10";
        dub.language = "en (dubbed-auto)";
        StreamCandidate orig = aac();
        orig.url = "https://example.invalid/orig";
        orig.audioTrackId = "pt-BR.4";
        orig.language = "pt-BR (original)";
        List<StreamCandidate> list = new ArrayList<>(Arrays.asList(
                video("137", "video/mp4; codecs=\"avc1.640028\"", 1080, 30, 4_000_000), dub, orig));
        assertEquals("https://example.invalid/orig", StreamPicker.pick(list, null).audio.url);
    }

    @Test
    public void sixtyFpsVideoGets720p60NotSd() {
        // A 60 fps video: YouTube has 720p / 1080p only at 60 fps, lower ones at 30
        List<StreamCandidate> list = new ArrayList<>(Arrays.asList(
                video("299", "video/mp4; codecs=\"avc1.64002a\"", 1080, 60, 6_000_000),
                video("298", "video/mp4; codecs=\"avc1.4d4020\"", 720, 60, 3_500_000),
                video("135", "video/mp4; codecs=\"avc1.4d401e\"", 480, 30, 1_000_000),
                aac()));
        StreamPicker.Selection s = StreamPicker.pick(list, null);
        assertEquals("298", s.video.itag);
        assertEquals("720p60 H.264 + AAC", s.label());
    }

    @Test
    public void vp9FavouritePicks4kWebmAsDashAndAvoidsHdr() {
        QualityPreset vp9 = new QualityPreset("x", "Sala", QualityPreset.Codec.VP9, 2160, 60);
        StreamPicker.Selection s = StreamPicker.pick(youtubeLike(), null, vp9);
        assertEquals("315", s.video.itag);
        assertTrue(s.needsDash());
        assertEquals("2160p60 VP9 + AAC", s.label());
    }

    @Test
    public void respectsFrameRateLimit() {
        QualityPreset vp9 = new QualityPreset("x", "Sala", QualityPreset.Codec.VP9, 2160, 30);
        assertEquals("313", StreamPicker.pick(youtubeLike(), null, vp9).video.itag);
    }

    @Test
    public void av1StaysMp4() {
        QualityPreset av1 = new QualityPreset("x", "Quarto", QualityPreset.Codec.AV1, 2160, 60);
        StreamPicker.Selection s = StreamPicker.pick(youtubeLike(), null, av1);
        assertEquals("401", s.video.itag);
        assertFalse(s.needsDash());
    }

    @Test
    public void missingCodecFallsBackToH264() {
        List<StreamCandidate> onlyH264 = new ArrayList<>();
        for (StreamCandidate c : youtubeLike()) {
            if (!c.isWebm() && !c.isAv1()) {
                onlyH264.add(c);
            }
        }
        QualityPreset vp9 = new QualityPreset("x", "Sala", QualityPreset.Codec.VP9, 2160, 60);
        StreamPicker.Selection s = StreamPicker.pick(onlyH264, null, vp9);
        assertNotNull(s.video);
        assertEquals("299", s.video.itag); // best H.264 within 1080p and the favourite's 60 fps
    }

    @Test
    public void webmManifestUsesYoutubeRanges() {
        StreamCandidate v = video("315", "video/webm; codecs=\"vp9\"", 2160, 60, 25_000_000);
        StreamCandidate a = aac();
        String mpd = DashManifest.build(v, DashManifest.Ranges.of(v), "v.webm",
                a, new DashManifest.Ranges(631, 632, 1500), "a.mp4", 60_000);
        assertTrue(mpd, mpd.contains("mimeType=\"video/webm\""));
        assertTrue(mpd, mpd.contains("codecs=\"vp9\""));
        assertTrue(mpd, mpd.contains("indexRange=\"701-2000\""));
        assertTrue(mpd, mpd.contains("<Initialization range=\"0-700\"/>"));
        assertTrue(mpd, mpd.contains("indexRange=\"632-1500\""));
    }

    @Test
    public void ruleLabelsShowTheSixtyFpsEquivalent() {
        org.junit.Assert.assertEquals("1080p30 ou 720p60 H.264", QualityPreset.builtIn().ruleLabel("ou"));
        org.junit.Assert.assertEquals("2160p30 ou 1440p60 VP9",
                new QualityPreset("x", "x", QualityPreset.Codec.VP9, 2160, 30).ruleLabel("ou"));
        org.junit.Assert.assertEquals("1440p30 ou 720p60 VP9",
                new QualityPreset("x", "x", QualityPreset.Codec.VP9, 1440, 30).ruleLabel("ou"));
        org.junit.Assert.assertEquals("1080p60 H.264",
                new QualityPreset("x", "x", QualityPreset.Codec.H264, 1080, 60).ruleLabel("ou"));
        org.junit.Assert.assertEquals("720p30 H.264",
                new QualityPreset("x", "x", QualityPreset.Codec.H264, 720, 30).ruleLabel("ou"));
    }

    @Test
    public void choicesAreTheH264OnesThenTheSingleFile() {
        List<QualityPreset> c = QualityPreset.choices();
        assertEquals(5, c.size());
        assertEquals("720p30 H.264", c.get(0).ruleLabel("ou"));
        assertEquals("720p60 H.264", c.get(1).ruleLabel("ou"));
        assertTrue(c.get(2).isBuiltIn());
        assertEquals("1080p60 H.264", c.get(3).ruleLabel("ou"));
        assertFalse(c.get(3).isSingleFile());
        assertTrue(c.get(4).isSingleFile());
        assertEquals("360p H.264", c.get(4).ruleLabel("ou"));
        for (QualityPreset p : c) {
            assertEquals(QualityPreset.Codec.H264, p.codec);
        }
    }

    private static MediaSpec spec(List<StreamCandidate> adaptive, List<StreamCandidate> progressive) {
        return new MediaSpec("id", adaptive, progressive, "", "", null, 60_000, 0, java.util.Collections.emptyMap());
    }

    @Test
    public void the360pChoiceSendsTheSingleFile() {
        List<StreamCandidate> file = java.util.Collections.singletonList(
                video("18", "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"", 360, 30, 500_000));
        MediaSpec both = spec(youtubeLike(), file);
        assertEquals("360p H.264", both.pickedFor(QualityPreset.choices().get(4)).streams.label());
        assertEquals("1080p30 H.264 + AAC", both.pickedFor(QualityPreset.builtIn()).streams.label());
    }

    @Test
    public void the360pChoiceWithoutASingleFileJoins360p() {
        List<StreamCandidate> list = youtubeLike();
        list.add(video("134", "video/mp4; codecs=\"avc1.4d401e\"", 360, 30, 600_000));
        StreamPicker.Selection s = spec(list, new ArrayList<>()).pickedFor(QualityPreset.choices().get(4)).streams;
        assertEquals("134", s.video.itag);
        assertEquals("140", s.audio.itag);
    }
}
