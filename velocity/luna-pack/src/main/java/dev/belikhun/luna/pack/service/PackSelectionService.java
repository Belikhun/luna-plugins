package dev.belikhun.luna.pack.service;

import com.velocitypowered.api.proxy.player.ResourcePackInfo;
import dev.belikhun.luna.pack.model.PackCatalogSnapshot;
import dev.belikhun.luna.pack.model.PackFormat;
import dev.belikhun.luna.pack.model.ResolvedPack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class PackSelectionService {
	private static final Comparator<ResolvedPack> ORDER = Comparator
		.comparingInt((ResolvedPack pack) -> pack.definition().priority())
		.thenComparing(pack -> pack.definition().normalizedName());

	/**
	 * The packs a client with `clientFormat` should hold on `serverName`.
	 * A null clientFormat skips the version filter (filtering disabled); a pack
	 * with no declared range is never filtered.
	 */
	public List<ResolvedPack> selectForServer(PackCatalogSnapshot snapshot, String serverName, PackFormat clientFormat) {
		List<ResolvedPack> selected = new ArrayList<>();
		for (ResolvedPack pack : snapshot.resolvedPacks()) {
			if (!pack.available()) {
				continue;
			}
			if (!pack.definition().enabled()) {
				continue;
			}
			if (!pack.definition().matchesServer(serverName)) {
				continue;
			}
			if (!pack.loadableBy(clientFormat)) {
				continue;
			}
			selected.add(pack);
		}
		selected.sort(ORDER);
		return selected;
	}

	public Delta computeDelta(List<ResolvedPack> desired, Map<String, ResourcePackInfo> loadedByName) {
		Set<String> loadedNormalizedNames = loadedByName.keySet();
		Set<String> desiredNames = new LinkedHashSet<>();
		for (ResolvedPack pack : desired) {
			desiredNames.add(pack.definition().normalizedName());
		}

		List<ResolvedPack> toLoad = new ArrayList<>();
		Set<String> rebuiltNames = new LinkedHashSet<>();
		for (ResolvedPack pack : desired) {
			String name = pack.definition().normalizedName();
			if (!loadedNormalizedNames.contains(name)) {
				toLoad.add(pack);
			} else if (hashChanged(loadedByName.get(name), pack)) {
				// Same pack, new file (e.g. lunaglyph after a glyph reload): swap it.
				toLoad.add(pack);
				rebuiltNames.add(name);
			}
		}

		List<Map.Entry<String, ResourcePackInfo>> toUnload = new ArrayList<>();
		for (Map.Entry<String, ResourcePackInfo> loaded : loadedByName.entrySet()) {
			if (!desiredNames.contains(loaded.getKey()) || rebuiltNames.contains(loaded.getKey())) {
				toUnload.add(loaded);
			}
		}

		return new Delta(toLoad, toUnload);
	}

	/**
	 * True only when both sides carry a real SHA-1 and they differ. A missing or
	 * malformed hash counts as unchanged, so a pack without one is not resent on
	 * every server switch.
	 */
	private static boolean hashChanged(ResourcePackInfo loaded, ResolvedPack pack) {
		if (loaded == null) {
			return false;
		}

		String current = pack.sha1() == null ? "" : pack.sha1().trim().toLowerCase(Locale.ROOT);
		if (!current.matches("[0-9a-f]{40}")) {
			return false;
		}

		byte[] sent = loaded.getHash();
		if (sent == null || sent.length != 20) {
			return false;
		}

		return !HexFormat.of().formatHex(sent).equals(current);
	}

	public record Delta(
		List<ResolvedPack> toLoad,
		List<Map.Entry<String, ResourcePackInfo>> toUnload
	) {
		public boolean isEmpty() {
			return toLoad.isEmpty() && toUnload.isEmpty();
		}
	}
}
