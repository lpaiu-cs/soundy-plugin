package com.waris4ly.soundy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SoundyAudioTrackPlaybackTest {

	private static final long[] DURATIONS = {10007L, 9984L, 1407L};

	private final ExecutorService prefetchExecutor = Executors.newSingleThreadExecutor();

	@AfterEach
	void shutdown() {
		prefetchExecutor.shutdownNow();
	}

	@Test
	void expiredSegmentRefreshesOnceAndContinuesAtSameIndex() throws IOException {
		FakeSource source = new FakeSource();
		// Expired while segment 0 played, after old/1 had been prefetched.
		source.rejected.addAll(List.of("old/1", "old/2"));

		assertEquals(List.of("old/init", "old/0", "new/1", "new/2"), readAll(provider(source, 0)));
		assertEquals(1, source.refreshes);
	}

	@Test
	void expiredInitSegmentRefreshesWhenChainOpens() throws IOException {
		FakeSource source = new FakeSource();
		source.rejected.addAll(List.of("old/init", "old/0", "old/1", "old/2"));

		assertEquals(List.of("new/init", "new/1", "new/2"), readAll(provider(source, 1)));
		assertEquals(1, source.refreshes);
	}

	@Test
	void refreshedPlaylistThatDoesNotLineUpFails() {
		FakeSource source = new FakeSource();
		source.rejected.add("old/init");
		source.fresh = playlist("new", 10007L, 9984L);

		assertThrows(IOException.class, provider(source, 0)::next);
	}

	@Test
	void refreshPreservesFractionalBoundariesWhenOnlyUrlsChange() throws IOException {
		var original = SoundyHlsPlaylistParser.parse(new String[]{"#EXT-X-MAP:URI=\"init\"", "#EXTINF:1.000500,", "0"},
				URI.create("https://old/"));
		FakeSource source = new FakeSource();
		source.rejected.add(original.initUrl);
		source.fresh = new SoundyHlsPlaylistParser.Playlist("new/init",
				List.of(original.segments.get(0).withUrl("new/0")));
		try (var provider = new SoundyAudioTrack.Fmp4StreamProvider(source, prefetchExecutor, original, 0)) {
			assertEquals(List.of("new/init", "new/0"), readAll(provider));
		}

		source.fresh = playlist("new", 1000L);
		try (var provider = new SoundyAudioTrack.Fmp4StreamProvider(source, prefetchExecutor, original, 0)) {
			assertThrows(IOException.class, provider::next);
		}
	}

	@Test
	void urlRejectedAfterRefreshFailsWithoutAnotherRefresh() {
		FakeSource source = new FakeSource();
		source.rejected.addAll(List.of("old/init", "new/init"));

		assertThrows(IOException.class, provider(source, 0)::next);
		assertEquals(1, source.refreshes);
	}

	@Test
	void chainPastLastSegmentHoldsOnlyInit() throws IOException {
		FakeSource source = new FakeSource();

		assertEquals(List.of("old/init"), readAll(provider(source, DURATIONS.length)));
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void cancelsInFlightPrefetchOnCloseOrInterruptedRead(boolean interruptRead) throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch cancelled = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		FakeSource source = new FakeSource() {
			@Override
			public byte[] fetch(String url) {
				if (url.equals("old/0")) {
					started.countDown();
					try {
						release.await();
					} catch (InterruptedException e) {
						cancelled.countDown();
						Thread.currentThread().interrupt();
					}
				}
				return super.fetch(url);
			}
		};

		try {
			try (var provider = provider(source, 0)) {
				provider.next().close();
				assertTrue(started.await(5, TimeUnit.SECONDS));
				if (interruptRead) {
					Thread.currentThread().interrupt();
					try {
						IOException error = assertThrows(IOException.class, provider::next);
						assertInstanceOf(InterruptedException.class, error.getCause());
						assertTrue(Thread.currentThread().isInterrupted());
					} finally {
						Thread.interrupted();
					}
				}
			}
			assertTrue(cancelled.await(5, TimeUnit.SECONDS));
		} finally {
			release.countDown();
		}
	}

	@Test
	void seekAtOrPastEndOpensPastLastSegment() {
		List<SoundyHlsPlaylistParser.Segment> segments = playlist("old", DURATIONS).segments; // 21398 ms

		assertEquals(0, SoundyAudioTrack.seekSegmentIndex(segments, 21398, 0));
		assertEquals(2, SoundyAudioTrack.seekSegmentIndex(segments, 21398, 21397));
		assertEquals(3, SoundyAudioTrack.seekSegmentIndex(segments, 21398, 21398));
		assertEquals(3, SoundyAudioTrack.seekSegmentIndex(segments, 21398, 60000));
		// The track length decides the end when known, the playlist total
		// otherwise.
		assertEquals(2, SoundyAudioTrack.seekSegmentIndex(segments, 21500, 21450));
		assertEquals(3, SoundyAudioTrack.seekSegmentIndex(segments, 0, 21398));
	}

	@Test
	void secretTokenComesFromPrivatePermalink() {
		assertEquals("s-8Pjrp",
				info("https://soundcloud.com/jaimemf/youtube-dl-test-video-a-y-baw/s-8Pjrp").getSecretToken());
		assertNull(info("https://soundcloud.com/jhfly/poetic-justice").getSecretToken());
		// A public track whose slug merely starts with "s-".
		assertNull(info("https://soundcloud.com/someone/s-curve").getSecretToken());
		assertNull(info(null).getSecretToken());
	}

	private static SoundyAudioTrackInfo info(String uri) {
		return new SoundyAudioTrackInfo("title", "author", 9927, "1", uri, 1, null);
	}

	private SoundyAudioTrack.Fmp4StreamProvider provider(FakeSource source, int startSegment) {
		return new SoundyAudioTrack.Fmp4StreamProvider(source, prefetchExecutor, playlist("old", DURATIONS),
				startSegment);
	}

	private static SoundyHlsPlaylistParser.Playlist playlist(String generation, long... durations) {
		List<SoundyHlsPlaylistParser.Segment> segments = new ArrayList<>();
		for (int i = 0; i < durations.length; i++) {
			segments.add(new SoundyHlsPlaylistParser.Segment(generation + "/" + i, durations[i]));
		}
		return new SoundyHlsPlaylistParser.Playlist(generation + "/init", segments);
	}

	private static List<String> readAll(SoundyAudioTrack.Fmp4StreamProvider provider) throws IOException {
		List<String> bodies = new ArrayList<>();
		InputStream stream;
		while ((stream = provider.next()) != null) {
			bodies.add(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
		}
		return bodies;
	}

	/** Serves each URL as its own body; rejected URLs answer like a 403. */
	private static class FakeSource implements SoundyAudioTrack.SegmentSource {
		final Set<String> rejected = new HashSet<>();
		SoundyHlsPlaylistParser.Playlist fresh = playlist("new", DURATIONS);
		int refreshes;

		@Override
		public byte[] fetch(String url) {
			return rejected.contains(url) ? null : url.getBytes(StandardCharsets.UTF_8);
		}

		@Override
		public SoundyHlsPlaylistParser.Playlist refresh() {
			refreshes++;
			return fresh;
		}
	}
}
