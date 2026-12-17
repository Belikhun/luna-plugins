package dev.belikhun.luna.modsync.api.server;

import java.util.ArrayList;
import java.util.List;

/**
 * The outcome of a modsync command, shown to whoever ran it and written to
 * {@code modsync/report.json} for an agent to read.
 *
 * @param ok      whether it did what was asked
 * @param summary one line
 * @param lines   detail, one item per line
 */
public record Report(boolean ok, String summary, List<String> lines) {
	/**
	 * @param summary one line
	 * @param lines   detail
	 * @return a success
	 */
	public static Report ok(String summary, List<String> lines) {
		return new Report(true, summary, List.copyOf(lines));
	}

	/**
	 * @param summary one line
	 * @return a success with no detail
	 */
	public static Report ok(String summary) {
		return new Report(true, summary, List.of());
	}

	/**
	 * @param summary what went wrong
	 * @return a failure
	 */
	public static Report fail(String summary) {
		return new Report(false, summary, List.of());
	}

	/**
	 * @param summary what went wrong
	 * @param lines   detail
	 * @return a failure
	 */
	public static Report fail(String summary, List<String> lines) {
		return new Report(false, summary, List.copyOf(lines));
	}

	/**
	 * The detail, at most a number of lines, with a count of what was cut.
	 *
	 * @param max lines to keep
	 * @return the lines
	 */
	public List<String> head(int max) {
		if (lines.size() <= max) {
			return lines;
		}

		List<String> out = new ArrayList<>(lines.subList(0, max));

		out.add("… " + (lines.size() - max) + " more in modsync/report.json");

		return out;
	}
}
