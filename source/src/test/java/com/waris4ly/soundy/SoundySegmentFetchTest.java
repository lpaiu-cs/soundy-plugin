package com.waris4ly.soundy;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SoundySegmentFetchTest {
	@ParameterizedTest
	@CsvSource({"init, 1", "media, 1", "init, 3", "media, 3"})
	void retriesEmptySegmentsWithoutSkippingThem(String target, int emptyResponses) throws IOException {
		AtomicInteger attempts = new AtomicInteger();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			try (exchange) {
				String path = exchange.getRequestURI().getPath();
				if (path.equals("/" + target) && attempts.incrementAndGet() <= emptyResponses) {
					exchange.sendResponseHeaders(200, -1);
				} else {
					exchange.sendResponseHeaders(200, 1);
					exchange.getResponseBody().write(path.equals("/init") ? 1 : 2);
				}
			}
		});
		SoundySourceManager manager = new SoundySourceManager();
		server.start();
		try {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			var playlist = new SoundyHlsPlaylistParser.Playlist(base + "/init",
					List.of(new SoundyHlsPlaylistParser.Segment(base + "/media", 1000L)));
			var info = new SoundyAudioTrackInfo("title", "author", 1000, "1", base, 1, null);
			var source = new SoundyAudioTrack(info, manager).new Fmp4Player(playlist, null);
			try (var provider = new SoundyAudioTrack.Fmp4StreamProvider(source, manager.getPrefetchExecutor(), playlist,
					0)) {
				if (emptyResponses == 1) {
					assertArrayEquals(new byte[]{1}, provider.next().readAllBytes());
					assertArrayEquals(new byte[]{2}, provider.next().readAllBytes());
					assertEquals(2, attempts.get());
				} else {
					if (target.equals("media")) {
						provider.next().close();
					}
					assertThrows(IOException.class, provider::next);
					assertEquals(3, attempts.get());
				}
			}
		} finally {
			manager.shutdown();
			server.stop(0);
		}
	}
}
