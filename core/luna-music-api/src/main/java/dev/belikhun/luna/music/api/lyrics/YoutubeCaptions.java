package dev.belikhun.luna.music.api.lyrics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads YouTube's automatic captions (the json3 form of the original-language
 * track, "vi-orig") into enhanced LRC.
 *
 * Speech recognition times every word against the very upload that plays:
 * each caption event is a line, and each of its segments carries its offset
 * from the event's start. Captions are rolling, so an event's own duration
 * runs into the next one; a line ends where the next begins. Sound tags such
 * as "[âm nhạc]" or "[Music]" are dropped.
 */
public final class YoutubeCaptions {
	/** The last word of a line is held at most this long when nothing follows it. */
	private static final long LAST_WORD_MILLIS = 1500;

	private YoutubeCaptions() {
	}

	private record Word(long start, String text) {
	}

	private record Line(long start, long end, List<Word> words) {
	}

	/**
	 * Enhanced LRC for a json3 caption track, or null when it is not timed word
	 * by word (a manual or translated track times whole lines only) or holds no
	 * words at all.
	 */
	public static String toLrc(String json3) {
		JsonArray events;

		try {
			JsonElement parsed = JsonParser.parseString(json3);

			if (!parsed.isJsonObject() || !parsed.getAsJsonObject().has("events")) {
				return null;
			}

			events = parsed.getAsJsonObject().getAsJsonArray("events");
		} catch (RuntimeException exception) {
			return null;
		}

		List<Line> lines = new ArrayList<>();
		boolean timedWords = false;

		for (JsonElement element : events) {
			if (!element.isJsonObject()) {
				continue;
			}

			JsonObject event = element.getAsJsonObject();

			if (!event.has("segs") || event.has("aAppend")) {
				continue;
			}

			long start = number(event, "tStartMs");
			long end = start + number(event, "dDurationMs");
			List<Word> words = new ArrayList<>();

			for (JsonElement segment : event.getAsJsonArray("segs")) {
				if (!segment.isJsonObject()) {
					continue;
				}

				JsonObject seg = segment.getAsJsonObject();
				String text = seg.has("utf8") ? seg.get("utf8").getAsString() : "";
				String clean = text.replaceAll("\\[[^]]*]", " ").replace('\n', ' ').strip();

				if (clean.isEmpty()) {
					continue;
				}

				if (seg.has("tOffsetMs")) {
					timedWords = true;
				}

				words.add(new Word(start + number(seg, "tOffsetMs"), clean));
			}

			if (!words.isEmpty()) {
				lines.add(new Line(start, end, words));
			}
		}

		if (!timedWords || lines.isEmpty()) {
			return null;
		}

		StringBuilder lrc = new StringBuilder();

		for (int index = 0; index < lines.size(); index++) {
			Line line = lines.get(index);
			long lastStart = line.words().get(line.words().size() - 1).start();
			long next = index + 1 < lines.size() ? lines.get(index + 1).start() : Long.MAX_VALUE;
			long end = Math.min(Math.min(line.end(), next), lastStart + LAST_WORD_MILLIS);

			lrc.append('[').append(stamp(line.start())).append(']');

			for (Word word : line.words()) {
				lrc.append('<').append(stamp(word.start())).append('>').append(word.text()).append(' ');
			}

			lrc.append('<').append(stamp(Math.max(end, lastStart + 100))).append(">\n");
		}

		return lrc.toString();
	}

	private static long number(JsonObject object, String key) {
		try {
			return object.has(key) ? object.get(key).getAsLong() : 0;
		} catch (RuntimeException exception) {
			return 0;
		}
	}

	/** mm:ss.mmm, which the LRC reader takes to the millisecond. */
	private static String stamp(long millis) {
		long clamped = Math.max(0, millis);
		return String.format(Locale.ROOT, "%02d:%02d.%03d", clamped / 60_000, clamped / 1000 % 60, clamped % 1000);
	}
}
