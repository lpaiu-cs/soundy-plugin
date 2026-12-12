package com.waris4ly.soundy;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SoundyAudioTrackSeekMappingTest {

	private static SoundyHlsPlaylistParser.Segment segment(Long durationMs) {
		return new SoundyHlsPlaylistParser.Segment("https://seg.example/" + durationMs + ".m4s", durationMs);
	}

	@Test
	void fractionalDurationsDoNotAccumulateSeekDrift() {
		List<String> lines = new ArrayList<>();
		for (int i = 0; i < 361; i++) {
			lines.add("#EXTINF:10.007800,");
			lines.add("a" + i + ".m4s");
			lines.add("#EXTINF:9.984580,");
			lines.add("b" + i + ".m4s");
		}
		var segments = SoundyHlsPlaylistParser.parse(lines.toArray(String[]::new),
				URI.create("https://cdn.example/")).segments;

		// Segment 720 starts at 7,197,256.8 ms.
		assertEquals(719, SoundyAudioTrack.seekSegmentIndex(segments, 7_217_249, 7_197_000));
		assertEquals(719, SoundyAudioTrack.segmentIndexFor(segments, 7_197_256));
		assertEquals(720, SoundyAudioTrack.segmentIndexFor(segments, 7_197_257));
		assertEquals(7_197_256, SoundyAudioTrack.totalDurationMs(segments.subList(0, 720)));
	}

	@Test
	void fractionalEndUsesThePlaylistOnlyWhenTrackLengthIsUnknown() {
		var segments = SoundyHlsPlaylistParser.parse(
				new String[]{"#EXTINF:1.000500,", "a.m4s", "#EXTINF:1.000500,", "b.m4s", "#EXTINF:1.000500,", "c.m4s"},
				URI.create("https://cdn.example/")).segments;
		assertEquals(0, SoundyAudioTrack.segmentIndexFor(segments, 1000));
		assertEquals(2, SoundyAudioTrack.segmentIndexFor(segments, 2001));
		assertEquals(2, SoundyAudioTrack.seekSegmentIndex(segments, 0, 3001));
		assertEquals(3, SoundyAudioTrack.seekSegmentIndex(segments, 0, 3002));
		assertEquals(3, SoundyAudioTrack.seekSegmentIndex(segments, 3001, 3001));
	}

	@Test
	void mapsPositionToContainingSegment() {
		List<SoundyHlsPlaylistParser.Segment> segments = Arrays.asList(segment(10007L), segment(9984L), segment(1407L));

		assertEquals(0, SoundyAudioTrack.segmentIndexFor(segments, 0));
		assertEquals(0, SoundyAudioTrack.segmentIndexFor(segments, 10006));
		assertEquals(1, SoundyAudioTrack.segmentIndexFor(segments, 10007));
		assertEquals(1, SoundyAudioTrack.segmentIndexFor(segments, 19990));
		assertEquals(2, SoundyAudioTrack.segmentIndexFor(segments, 19991));
	}

	@Test
	void beyondTotalLandsOnLastSegmentNotPastEnd() {
		List<SoundyHlsPlaylistParser.Segment> segments = Arrays.asList(segment(10007L), segment(9984L));

		assertEquals(1, SoundyAudioTrack.segmentIndexFor(segments, 19991));
		assertEquals(1, SoundyAudioTrack.segmentIndexFor(segments, 60000));
	}

	@Test
	void unknownDurationStopsFurtherMapping() {
		List<SoundyHlsPlaylistParser.Segment> segments = Arrays.asList(segment(10007L), segment(null), segment(1000L));

		assertEquals(1, SoundyAudioTrack.segmentIndexFor(segments, 15000));
	}

	@Test
	void emptyPlaylistMapsToZero() {
		assertEquals(0, SoundyAudioTrack.segmentIndexFor(Collections.emptyList(), 0));
		assertEquals(0, SoundyAudioTrack.segmentIndexFor(Collections.emptyList(), 12345));
	}

	@Test
	void totalDurationSumsKnownDurations() {
		List<SoundyHlsPlaylistParser.Segment> segments = Arrays.asList(segment(10007L), segment(null), segment(1407L));

		assertEquals(11414L, SoundyAudioTrack.totalDurationMs(segments));
		assertEquals(0L, SoundyAudioTrack.totalDurationMs(Collections.emptyList()));
	}
}
