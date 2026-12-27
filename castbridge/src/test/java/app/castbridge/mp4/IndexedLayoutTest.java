package app.castbridge.mp4;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class IndexedLayoutTest {
    private int mReads;

    private List<FragmentSamples> headers(FakeTrack track, TrackIndex index, int guess) throws IOException {
        List<FragmentSamples> out = new ArrayList<>();
        for (TrackIndex.Fragment f : index.fragments) {
            out.add(FragmentSamples.read((offset, length) -> {
                mReads++;
                assertTrue("inside the fragment", offset >= 0 && length > 0 && offset + length <= f.size);
                int from = (int) (f.offset + offset);
                return Arrays.copyOfRange(track.file, from, from + length);
            }, f, FragmentSamples.Defaults.of(index), guess));
        }
        return out;
    }

    private byte[] join(FakeTrack video, FakeTrack audio, int guess) throws IOException {
        TrackIndex v = video.index();
        TrackIndex a = audio.index();
        IndexedLayout layout = IndexedLayout.build(v, headers(video, v, guess), a, headers(audio, a, guess));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(layout.header);
        double last = 0;
        for (IndexedLayout.Part p : layout.parts) {
            boolean isVideo = p.trackId == IndexedLayout.VIDEO_TRACK_ID;
            long from = (isVideo ? v : a).fragments.get(p.fragment).offset + p.offset;
            out.write((isVideo ? video : audio).file, (int) from, (int) p.length);
            assertTrue("in time order", p.timeSec >= last);
            last = p.timeSec;
        }
        assertEquals(layout.totalLength, out.size());
        return out.toByteArray();
    }

    @Test
    public void everyFrameIsFoundThroughTheIndex() throws IOException {
        FakeTrack video = FakeTrack.video(4, 30);
        FakeTrack audio = FakeTrack.audio(2);
        Mp4Reader reader = new Mp4Reader(join(video, audio, 4096));
        Mp4Reader.assertSame(video.samples, reader.samples(1));
        Mp4Reader.assertSame(audio.samples, reader.samples(2));
        // The source's edit lists stay: sound and image keep their distance
        assertEquals(1024, reader.edit(1)[1]);
        assertEquals(1024, reader.edit(2)[1]);
    }

    @Test
    public void aShortFirstReadGivesTheSame() throws IOException {
        FakeTrack video = FakeTrack.video(2, 60);
        FakeTrack audio = FakeTrack.audio(1);
        assertArrayEquals(join(video, audio, 1 << 20), join(video, audio, 64));
        mReads = 0;
        join(video, audio, 1 << 16);
        assertEquals("one request per fragment", 3, mReads);
    }

    @Test
    public void aBrokenHeaderIsAnErrorNotACrash() throws IOException {
        FakeTrack video = FakeTrack.video(1, 30);
        TrackIndex index = video.index();
        int moof = (int) index.fragments.get(0).offset;
        Mp4.put32(video.file, moof, 0x7FFFFFFF);
        try {
            headers(video, index, 4096);
            fail();
        } catch (IOException expected) {
            // said so
        }
    }
}
