package dev.belikhun.luna.pack.model;

import dev.belikhun.luna.pack.config.PackDefinition;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record PackCatalogSnapshot(
	Map<String, PackDefinition> definitionsById,
	Map<String, ResolvedPack> resolvedById,
	PackReloadReport report
) {
	public static PackCatalogSnapshot empty() {
		return new PackCatalogSnapshot(Map.of(), Map.of(), PackReloadReport.empty());
	}

	public Collection<ResolvedPack> resolvedPacks() {
		return resolvedById.values();
	}

	/** The pack an operator named: its id, or anything that slugs to it (its display name, its file name). */
	public ResolvedPack findResolved(String packName) {
		if (packName == null) {
			return null;
		}
		return resolvedById.get(PackDefinition.slug(packName));
	}

	public static PackCatalogSnapshot from(Map<String, PackDefinition> definitions, Collection<ResolvedPack> resolved, PackReloadReport report) {
		Map<String, ResolvedPack> resolvedMap = new LinkedHashMap<>();
		for (ResolvedPack value : resolved) {
			resolvedMap.put(value.definition().id(), value);
		}
		return new PackCatalogSnapshot(
			Collections.unmodifiableMap(new LinkedHashMap<>(definitions)),
			Collections.unmodifiableMap(resolvedMap),
			report
		);
	}
}
