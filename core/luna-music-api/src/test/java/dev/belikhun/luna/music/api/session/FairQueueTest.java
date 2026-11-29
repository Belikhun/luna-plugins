package dev.belikhun.luna.music.api.session;

import dev.belikhun.luna.music.api.model.Requester;
import dev.belikhun.luna.music.api.model.Track;
import dev.belikhun.luna.music.api.model.TrackRequest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FairQueueTest {
	private static final Requester ALICE = new Requester(UUID.randomUUID(), "alice", false);
	private static final Requester BOB = new Requester(UUID.randomUUID(), "bob", false);
	private static final Requester CAROL = new Requester(UUID.randomUUID(), "carol", false);

	private static TrackRequest request(Requester requester, String title) {
		return TrackRequest.of(new Track("test:" + title, title, "", 60, "https://example.invalid/" + title, false, false, "", ""), requester);
	}

	private static List<String> drain(FairQueue queue) {
		List<String> titles = new ArrayList<>();

		while (queue.size() > 0) {
			titles.add(queue.poll().track().title());
		}

		return titles;
	}

	@Test
	void takesTurnsBetweenRequesters() {
		FairQueue queue = new FairQueue();
		queue.add(request(ALICE, "a1"));
		queue.add(request(ALICE, "a2"));
		queue.add(request(ALICE, "a3"));
		queue.add(request(BOB, "b1"));
		queue.add(request(BOB, "b2"));

		assertEquals(List.of("a1", "b1", "a2", "b2", "a3"), drain(queue));
	}

	@Test
	void latecomerJoinsTheCurrentRound() {
		FairQueue queue = new FairQueue();
		queue.add(request(ALICE, "a1"));
		queue.add(request(ALICE, "a2"));
		queue.add(request(ALICE, "a3"));

		assertEquals("a1", queue.poll().track().title());

		// carol arrives while a1 plays: she should not wait for a2 and a3
		queue.add(request(CAROL, "c1"));
		assertEquals(List.of("c1", "a2", "a3"), drain(queue));
	}

	@Test
	void playNextGoesAheadOfEveryRound() {
		FairQueue queue = new FairQueue();
		queue.add(request(ALICE, "a1"));
		queue.add(request(BOB, "b1"));
		queue.addNext(request(CAROL, "forced"));

		assertEquals(List.of("forced", "a1", "b1"), drain(queue));
	}

	@Test
	void skipVoteNeedsMoreThanHalf() {
		assertEquals(1, SkipVote.required(1, 0.5));
		assertEquals(2, SkipVote.required(2, 0.5));
		assertEquals(2, SkipVote.required(3, 0.5));
		assertEquals(3, SkipVote.required(4, 0.5));
		assertEquals(1, SkipVote.required(0, 0.5));
	}
}
