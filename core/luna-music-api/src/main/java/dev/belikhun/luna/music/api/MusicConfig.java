package dev.belikhun.luna.music.api;

import dev.belikhun.luna.core.api.config.YamlConfigFile;

import java.nio.file.Path;
import java.util.List;

/**
 * Everything the engine reads from config.yml, read once into plain values so
 * no thread below this ever touches the YAML document.
 *
 * @param cacheDirectory absolute; relative paths in the file resolve against the server root
 * @param audioFilter an ffmpeg {@code -af} chain, blank for none
 */
public record MusicConfig(
	String ytDlp,
	String ffmpeg,
	String ffprobe,
	List<String> ytDlpArgs,
	String searchPrefix,
	int searchResults,
	long resolveTimeoutSeconds,
	long downloadTimeoutSeconds,
	String maxFileSize,
	Path cacheDirectory,
	long cacheMaxBytes,
	long cacheMaxAgeSeconds,
	Path libraryDirectory,
	int bitrate,
	int volumePercent,
	String audioFilter,
	long maxDurationSeconds,
	boolean allowLive,
	long maxLiveSeconds,
	int maxPendingPerPlayer,
	int maxQueueLength,
	long cooldownSeconds,
	double skipRatio,
	long voteSeconds,
	long groupIdleSeconds,
	boolean listeningByDefault,
	boolean lyricsEnabled,
	String lyricsUrl,
	long lyricsToleranceSeconds,
	boolean lyricsByDefault,
	boolean simpMusicEnabled,
	String simpMusicUrl,
	String simpMusicAgent,
	boolean youtubeCaptionsEnabled,
	boolean lunaLyricsEnabled,
	String lunaLyricsUrl,
	String lunaLyricsToken,
	boolean lunaLyricsAdminsOnly,
	boolean autoplayEnabled,
	boolean autoplayByDefault,
	String autoplayName,
	int autoplayCandidates,
	int favoritesMax,
	int historyMax,
	boolean preferSongs
) {
	/**
	 * @param gameDirectory the server root, which relative paths resolve against
	 * @param configDirectory this module's config folder, home of the local library by default
	 */
	public static MusicConfig from(YamlConfigFile file, Path gameDirectory, Path configDirectory) {
		Path cache = resolve(gameDirectory, file.getString("cache.directory", "cache/lunamusic"));
		Path library = resolve(configDirectory, file.getString("library.directory", "library"));

		return new MusicConfig(
			file.getString("tools.yt-dlp", "yt-dlp"),
			file.getString("tools.ffmpeg", "ffmpeg"),
			file.getString("tools.ffprobe", "ffprobe"),
			List.copyOf(file.getStringList("tools.yt-dlp-args")),
			file.getString("search.prefix", "ytsearch"),
			clamp(file.getInt("search.results", 5), 1, 10),
			Math.max(5, file.getLong("tools.resolve-timeout-seconds", 30)),
			Math.max(30, file.getLong("tools.download-timeout-seconds", 300)),
			file.getString("tools.max-file-size", "200M"),
			cache,
			Math.max(64L, file.getLong("cache.max-megabytes", 2048)) * 1024L * 1024L,
			Math.max(1, file.getLong("cache.max-age-days", 30)) * 86_400L,
			library,
			clamp(file.getInt("audio.bitrate", 96_000), 16_000, 320_000),
			clamp(file.getInt("audio.volume", 70), 0, 200),
			file.getString("audio.filter", "loudnorm=I=-16:TP=-1.5:LRA=11"),
			Math.max(0, file.getLong("limits.max-duration-minutes", 60)) * 60L,
			file.getBoolean("limits.allow-live", true),
			Math.max(0, file.getLong("limits.max-live-minutes", 30)) * 60L,
			Math.max(1, file.getInt("limits.max-pending-per-player", 2)),
			Math.max(1, file.getInt("limits.max-queue-length", 50)),
			Math.max(0, file.getLong("limits.cooldown-seconds", 10)),
			Math.min(1.0, Math.max(0.0, file.getDouble("skip.vote-ratio", 0.5))),
			Math.max(5, file.getLong("skip.vote-seconds", 30)),
			Math.max(30, file.getLong("groups.idle-seconds", 300)),
			file.getBoolean("listening.default", true),
			file.getBoolean("lyrics.enabled", true),
			file.getString("lyrics.url", "https://lrclib.net"),
			Math.max(0, file.getLong("lyrics.duration-tolerance-seconds", 3)),
			file.getBoolean("lyrics.default", true),
			file.getBoolean("lyrics.simpmusic.enabled", true),
			file.getString("lyrics.simpmusic.url", "https://api-lyrics.simpmusic.org"),
			file.getString("lyrics.simpmusic.user-agent", "SimpMusicLyrics/1.0"),
			file.getBoolean("lyrics.youtube-captions.enabled", true),
			file.getBoolean("lyrics.luna.enabled", true),
			stripSlash(file.getString("lyrics.luna.url", "https://lyrics.mc.belikhun.dev")),
			file.getString("lyrics.luna.token", "").strip(),
			file.getBoolean("lyrics.luna.admins-only", false),
			file.getBoolean("autoplay.enabled", true),
			file.getBoolean("autoplay.default", true),
			file.getString("autoplay.requester-name", "Tự phát"),
			clamp(file.getInt("autoplay.candidates", 25), 5, 50),
			clamp(file.getInt("favorites.max", 200), 1, 1000),
			clamp(file.getInt("history.max", 100), 1, 1000),
			file.getBoolean("search.prefer-songs", true)
		);
	}

	private static Path resolve(Path base, String value) {
		Path path = Path.of(value == null || value.isBlank() ? "." : value);

		if (path.isAbsolute()) {
			return path.normalize();
		}

		return base.resolve(path).toAbsolutePath().normalize();
	}

	private static String stripSlash(String value) {
		String url = value == null ? "" : value.strip();

		while (url.endsWith("/")) {
			url = url.substring(0, url.length() - 1);
		}

		return url;
	}

	private static int clamp(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}
}
