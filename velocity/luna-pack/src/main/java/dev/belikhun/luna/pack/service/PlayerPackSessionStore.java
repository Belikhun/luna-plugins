package dev.belikhun.luna.pack.service;

import dev.belikhun.luna.pack.model.PlayerPackSession;

import dev.belikhun.luna.pack.model.ResolvedPack;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class PlayerPackSessionStore {
	private final ConcurrentMap<UUID, PlayerPackSession> sessions = new ConcurrentHashMap<>();

	public PlayerPackSession init(UUID playerId) {
		return sessions.computeIfAbsent(playerId, PlayerPackSession::new);
	}

	public PlayerPackSession getOrCreate(UUID playerId) {
		return sessions.computeIfAbsent(playerId, PlayerPackSession::new);
	}

	public PlayerPackSession get(UUID playerId) {
		return sessions.get(playerId);
	}

	public void remove(UUID playerId) {
		sessions.remove(playerId);
	}

	/** Filenames of the merged packs that online legacy clients hold or are downloading. */
	public Set<String> mergedFilesInUse() {
		Set<String> files = new HashSet<>();
		for (PlayerPackSession session : sessions.values()) {
			ResolvedPack held = session.legacyPack();
			if (held != null && LegacyPackMerger.isMergedFile(held.definition().filename())) {
				files.add(held.definition().filename());
			}
		}
		return files;
	}
}
