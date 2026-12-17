package dev.belikhun.luna.modsync.api.release;

import dev.belikhun.luna.modsync.api.format.FilePolicy;
import dev.belikhun.luna.modsync.api.format.FormatException;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The pack as the server describes it, in {@code modsync/pack.json}: identity, the
 * hosts players join it on, per-path rules and the options it enforces.
 *
 * @param pack          pack id
 * @param name          display name
 * @param loader        loader id
 * @param minecraft     game version
 * @param loaderVersion loader build
 * @param hosts         server addresses, lower case
 * @param rules         first match wins; checked before {@link #DEFAULT_RULES}
 * @param options       {@code options.txt} keys to enforce
 * @param upstream      the published pack players install from their launcher, e.g.
 *                      {@code Apocalypssia 4.2.9 (CurseForge)}; shown on the pack page
 * @param upstreamUrl   where that pack is published
 */
public record PackDefinition(
	String pack,
	String name,
	String loader,
	String minecraft,
	String loaderVersion,
	List<String> hosts,
	List<Rule> rules,
	Map<String, String> options,
	String upstream,
	String upstreamUrl
) {
	/** The policy given to paths that are not shipped at all. */
	public static final String EXCLUDE = "exclude";

	/**
	 * A rule.
	 *
	 * @param match  a {@link Glob}
	 * @param policy {@code replace}, {@code seed} or {@code exclude}
	 */
	public record Rule(String match, String policy) {
	}

	/**
	 * Applied after the pack's own rules. Code and assets the server depends on are
	 * enforced; configs are seeded, so a player's own settings survive while a config
	 * nobody touched still follows the pack. Junk an OS drops into folders is never
	 * shipped.
	 */
	public static final List<Rule> DEFAULT_RULES = List.of(
		new Rule("**/.DS_Store", EXCLUDE),
		new Rule("**/Thumbs.db", EXCLUDE),
		new Rule("**/desktop.ini", EXCLUDE),
		new Rule("mods/**", "replace"),
		new Rule("resourcepacks/**", "replace"),
		new Rule("shaderpacks/**", "replace"),
		new Rule("kubejs/**", "replace"),
		new Rule("defaultconfigs/**", "replace"),
		new Rule("**", "seed")
	);

	/**
	 * Reads and checks a definition.
	 *
	 * @param data UTF-8 JSON
	 * @return the definition
	 * @throws FormatException naming what is wrong
	 */
	public static PackDefinition read(byte[] data) {
		PackDefinition definition = ModsyncJson.gson().fromJson(new String(data, StandardCharsets.UTF_8), PackDefinition.class);

		if (definition == null || !ModsyncJson.isPackId(definition.pack())) {
			throw new FormatException("pack.json: bad pack id");
		}

		if (definition.loader() == null || !ModsyncJson.LOADERS.contains(definition.loader())) {
			throw new FormatException("pack.json: unknown loader " + definition.loader());
		}

		if (definition.minecraft() == null || definition.minecraft().isBlank()) {
			throw new FormatException("pack.json: minecraft version is missing");
		}

		for (Rule rule : definition.ruleList()) {
			policyOf(rule);
		}

		return definition;
	}

	/**
	 * The policy for a path, or null when it is excluded.
	 *
	 * @param path a pack path
	 * @return the policy, or null
	 */
	public FilePolicy policyFor(String path) {
		List<Rule> all = new ArrayList<>(ruleList());

		all.addAll(DEFAULT_RULES);

		for (Rule rule : all) {
			if (Glob.of(rule.match()).matches(path)) {
				return policyOf(rule);
			}
		}

		return FilePolicy.SEED;
	}

	/**
	 * Rules, never null.
	 *
	 * @return {@link #rules()} or an empty list
	 */
	public List<Rule> ruleList() {
		return rules == null
			? List.of()
			: rules;
	}

	/**
	 * Hosts, never null.
	 *
	 * @return {@link #hosts()} or an empty list
	 */
	public List<String> hostList() {
		return hosts == null
			? List.of()
			: hosts;
	}

	/**
	 * Options, never null.
	 *
	 * @return {@link #options()} or an empty map
	 */
	public Map<String, String> optionMap() {
		return options == null
			? Map.of()
			: options;
	}

	/**
	 * Display name, falling back to the id.
	 *
	 * @return the name
	 */
	public String displayName() {
		return name == null || name.isBlank()
			? pack
			: name;
	}

	private static FilePolicy policyOf(Rule rule) {
		if (rule.match() == null || rule.match().isEmpty()) {
			throw new FormatException("pack.json: a rule has no match");
		}

		if (EXCLUDE.equalsIgnoreCase(rule.policy())) {
			return null;
		}

		return FilePolicy.parse(rule.policy());
	}
}
