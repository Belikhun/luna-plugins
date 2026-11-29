package dev.belikhun.luna.music.api.session;

import dev.belikhun.luna.music.api.model.Requester;
import dev.belikhun.luna.music.api.model.TrackRequest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A queue that takes turns between requesters.
 *
 * Every entry gets a round number: one past its requester's previous entry, and
 * never earlier than the round now playing. Entries play by round, then by
 * arrival. So one person queuing five songs fills rounds 1 to 5, somebody
 * arriving afterwards lands in the round being played, and the two alternate
 * instead of the newcomer waiting out all five. A plain list is what lets one
 * person own the radio.
 *
 * An admin's "play next" goes ahead of every round.
 */
public final class FairQueue {
	private record Entry(TrackRequest request, long round, long sequence) {
	}

	private static final Comparator<Entry> ORDER = Comparator
		.comparingLong(Entry::round)
		.thenComparingLong(Entry::sequence);

	private final List<Entry> entries = new ArrayList<>();
	private final Map<String, Long> lastRound = new HashMap<>();
	private long currentRound;
	private long sequence;

	/** Add at the requester's next turn. */
	public synchronized void add(TrackRequest request) {
		String key = request.requester().turnKey();
		long round = Math.max(currentRound, lastRound.getOrDefault(key, 0L) + 1);
		lastRound.put(key, round);
		entries.add(new Entry(request, round, sequence++));
		entries.sort(ORDER);
	}

	/** Add ahead of everything else, behind earlier "play next"s. */
	public synchronized void addNext(TrackRequest request) {
		entries.add(new Entry(request, Long.MIN_VALUE, sequence++));
		entries.sort(ORDER);
	}

	/** Take the next entry to play, or null when empty. */
	public synchronized TrackRequest poll() {
		if (entries.isEmpty()) {
			return null;
		}

		Entry next = entries.remove(0);

		if (next.round() != Long.MIN_VALUE) {
			currentRound = Math.max(currentRound, next.round());
		}

		return next.request();
	}

	/** The entry {@link #poll()} would return, without taking it. */
	public synchronized TrackRequest peek() {
		return entries.isEmpty() ? null : entries.get(0).request();
	}

	/** Play order, first to last. */
	public synchronized List<TrackRequest> ordered() {
		List<TrackRequest> ordered = new ArrayList<>(entries.size());

		for (Entry entry : entries) {
			ordered.add(entry.request());
		}

		return ordered;
	}

	/** 1-based position of a request, 0 when it is not waiting. */
	public synchronized int positionOf(UUID requestId) {
		for (int index = 0; index < entries.size(); index++) {
			if (entries.get(index).request().id().equals(requestId)) {
				return index + 1;
			}
		}

		return 0;
	}

	public synchronized Optional<TrackRequest> remove(UUID requestId) {
		for (int index = 0; index < entries.size(); index++) {
			if (entries.get(index).request().id().equals(requestId)) {
				return Optional.of(entries.remove(index).request());
			}
		}

		return Optional.empty();
	}

	public synchronized int countFor(Requester requester) {
		int count = 0;

		for (Entry entry : entries) {
			if (entry.request().requestedBy(requester)) {
				count++;
			}
		}

		return count;
	}

	public synchronized boolean containsTrack(String trackKey) {
		for (Entry entry : entries) {
			if (entry.request().track().key().equals(trackKey)) {
				return true;
			}
		}

		return false;
	}

	public synchronized int size() {
		return entries.size();
	}

	/** Seconds until the end of the queue, counting only entries with a known length. */
	public synchronized long totalSeconds() {
		long total = 0;

		for (Entry entry : entries) {
			total += entry.request().track().durationSeconds();
		}

		return total;
	}

	public synchronized void clear() {
		entries.clear();
	}
}
