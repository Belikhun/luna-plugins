package dev.belikhun.luna.pack.config;

import dev.belikhun.luna.core.api.config.ConfigValues;
import dev.belikhun.luna.core.api.config.LunaYamlConfig;
import dev.belikhun.luna.core.api.logging.LunaLogger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class PackRepository {
	private Path packsDirectory;
	private final LunaLogger logger;

	public PackRepository(Path dataDirectory, LunaLogger logger) {
		this.packsDirectory = dataDirectory.resolve("packs");
		this.logger = logger.scope("PackRepository");
	}

	public void setPacksDirectory(Path packsDirectory) {
		if (packsDirectory == null) {
			return;
		}
		this.packsDirectory = packsDirectory.normalize();
	}

	public LoadResult load() {
		ensureDirectory();
		Map<String, PackDefinition> definitions = new LinkedHashMap<>();
		List<Path> invalidFiles = new ArrayList<>();
		int discovered = 0;

		try (var stream = Files.list(packsDirectory)) {
			List<Path> files = stream
				.filter(Files::isRegularFile)
				.filter(this::isYamlFile)
				.sorted()
				.toList();

			discovered = files.size();
			for (Path file : files) {
				PackDefinition definition = loadOne(file);
				if (definition == null) {
					invalidFiles.add(file);
					continue;
				}

				String key = definition.id();
				if (definitions.containsKey(key)) {
					logger.warn("Trùng id pack '" + key + "' tại " + file.getFileName() + ", bỏ qua.");
					invalidFiles.add(file);
					continue;
				}
				definitions.put(key, definition);
			}
		} catch (IOException exception) {
			logger.error("Không thể đọc thư mục packs: " + packsDirectory, exception);
		}

		return new LoadResult(discovered, definitions, invalidFiles);
	}

	public TemplateCreateResult createTemplate(String packNameRaw) {
		ensureDirectory();
		String id = normalizePackName(packNameRaw);
		if (id == null) {
			return TemplateCreateResult.invalidName();
		}

		LoadResult current = load();
		if (current.definitions().containsKey(id)) {
			return TemplateCreateResult.alreadyExists();
		}

		Path file = packsDirectory.resolve(id + ".yml");
		if (Files.exists(file)) {
			return TemplateCreateResult.alreadyExists();
		}

		String content = "name: \"" + packNameRaw.trim().replace("\"", "") + "\"\n"
			+ "filename: \"" + id + ".zip\"\n"
			+ "priority: 0\n"
			+ "required: false\n"
			+ "enabled: true\n"
			+ "servers:\n"
			+ "  - \"*\"\n";

		try {
			Files.writeString(file, content);
			logger.audit("Đã tạo template pack mới: " + file.getFileName());
			return TemplateCreateResult.created(file);
		} catch (IOException exception) {
			logger.error("Không thể tạo template pack: " + file.getFileName(), exception);
			return TemplateCreateResult.ioError();
		}
	}

	public ToggleResult setEnabled(String packName, boolean enabled) {
		String id = normalizePackName(packName);
		if (id == null) {
			return ToggleResult.invalidName();
		}

		LoadResult current = load();
		PackDefinition definition = current.definitions().get(id);
		if (definition == null) {
			return ToggleResult.notFound();
		}

		if (definition.enabled() == enabled) {
			return ToggleResult.noChange(definition.enabled());
		}

		try {
			Files.writeString(definition.sourceFile(), withEnabled(Files.readString(definition.sourceFile()), enabled));
			logger.audit("Đã cập nhật enabled=" + enabled + " cho pack " + definition.name());
			return ToggleResult.updated(definition.enabled(), enabled);
		} catch (IOException exception) {
			logger.error("Không thể cập nhật pack " + definition.sourceFile().getFileName(), exception);
			return ToggleResult.ioError();
		}
	}

	private void ensureDirectory() {
		if (Files.exists(packsDirectory)) {
			return;
		}

		try {
			Files.createDirectories(packsDirectory);
			logger.audit("Đã tạo thư mục packs tại " + packsDirectory);
		} catch (IOException exception) {
			logger.error("Không thể tạo thư mục packs: " + packsDirectory, exception);
		}
	}

	/** A pack id from what an operator typed: its id, its display name or its file name all slug to it. */
	private String normalizePackName(String value) {
		String id = PackDefinition.slug(value);
		if (id.isEmpty() || id.length() > 64) {
			return null;
		}
		return id;
	}

	/**
	 * The definition's text with only its {@code enabled:} line changed, so the
	 * id, comments and anything else an operator or the console wrote survive.
	 */
	static String withEnabled(String content, boolean enabled) {
		String newline = content.contains("\r\n") ? "\r\n" : "\n";
		String line = "enabled: " + enabled;
		java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(?m)^enabled:[^\r\n]*").matcher(content);

		if (matcher.find()) {
			return content.substring(0, matcher.start()) + line + content.substring(matcher.end());
		}

		String separator = content.isEmpty() || content.endsWith("\n") ? "" : newline;
		return content + separator + line + newline;
	}

	private PackDefinition loadOne(Path file) {
		try {
			Map<String, Object> map = LunaYamlConfig.loadMap(file);
			if (map.isEmpty()) {
				logger.warn("File pack không hợp lệ (rỗng hoặc sai định dạng): " + file.getFileName());
				return null;
			}

			String name = ConfigValues.string(map, "name", "");
			String stem = file.getFileName().toString().replaceFirst("(?i)\\.ya?ml$", "");
			String id = PackDefinition.slug(ConfigValues.string(map, "id", stem));
			if (id.isEmpty() || id.length() > 64) {
				logger.warn("id pack không hợp lệ trong " + file.getFileName() + ".");
				return null;
			}
			String filename = ConfigValues.string(map, "filename", "");
			if (name.isBlank() || filename.isBlank()) {
				logger.warn("Thiếu name hoặc filename trong " + file.getFileName());
				return null;
			}

			if (filename.contains("..") || filename.contains("/") || filename.contains("\\")) {
				logger.warn("filename không hợp lệ trong " + file.getFileName() + ": " + filename);
				return null;
			}

			int priority = ConfigValues.intValue(map, "priority", 0);
			boolean required = ConfigValues.booleanValue(map, "required", false);
			boolean enabled = ConfigValues.booleanValue(map, "enabled", true);
			List<String> servers = readServers(map.get("servers"));
			if (servers.isEmpty()) {
				logger.warn("servers trống hoặc không hợp lệ trong " + file.getFileName());
				return null;
			}

			return new PackDefinition(
				id,
				name.trim(),
				filename.trim(),
				priority,
				required,
				enabled,
				servers,
				file
			);
		} catch (RuntimeException exception) {
			logger.error("Không thể phân tích file pack " + file.getFileName() + ".", exception);
			return null;
		}
	}

	private boolean isYamlFile(Path path) {
		String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
		return name.endsWith(".yml") || name.endsWith(".yaml");
	}

	private List<String> readServers(Object raw) {
		Set<String> values = new LinkedHashSet<>();
		if (raw instanceof List<?> list) {
			for (Object item : list) {
				String value = PackDefinition.normalizeServerRule(String.valueOf(item));
				if (value != null) {
					values.add(value);
				}
			}
		} else if (raw != null) {
			String value = PackDefinition.normalizeServerRule(String.valueOf(raw));
			if (value != null) {
				values.add(value);
			}
		}
		return List.copyOf(values);
	}

	public record LoadResult(
		int discoveredFiles,
		Map<String, PackDefinition> definitions,
		List<Path> invalidFiles
	) {
	}

	public static final class TemplateCreateResult {
		private final boolean created;
		private final boolean alreadyExists;
		private final boolean invalidName;
		private final boolean ioError;
		private final Path path;

		private TemplateCreateResult(boolean created, boolean alreadyExists, boolean invalidName, boolean ioError, Path path) {
			this.created = created;
			this.alreadyExists = alreadyExists;
			this.invalidName = invalidName;
			this.ioError = ioError;
			this.path = path;
		}

		public static TemplateCreateResult created(Path path) {
			return new TemplateCreateResult(true, false, false, false, path);
		}

		public static TemplateCreateResult alreadyExists() {
			return new TemplateCreateResult(false, true, false, false, null);
		}

		public static TemplateCreateResult invalidName() {
			return new TemplateCreateResult(false, false, true, false, null);
		}

		public static TemplateCreateResult ioError() {
			return new TemplateCreateResult(false, false, false, true, null);
		}

		public boolean isCreated() {
			return created;
		}

		public boolean isAlreadyExists() {
			return alreadyExists;
		}

		public boolean isInvalidName() {
			return invalidName;
		}

		public boolean isIoError() {
			return ioError;
		}

		public Path path() {
			return path;
		}
	}

	public static final class ToggleResult {
		private final boolean updated;
		private final boolean notFound;
		private final boolean invalidName;
		private final boolean ioError;
		private final boolean oldEnabled;
		private final boolean newEnabled;

		private ToggleResult(boolean updated, boolean notFound, boolean invalidName, boolean ioError, boolean oldEnabled, boolean newEnabled) {
			this.updated = updated;
			this.notFound = notFound;
			this.invalidName = invalidName;
			this.ioError = ioError;
			this.oldEnabled = oldEnabled;
			this.newEnabled = newEnabled;
		}

		public static ToggleResult updated(boolean oldEnabled, boolean newEnabled) {
			return new ToggleResult(true, false, false, false, oldEnabled, newEnabled);
		}

		public static ToggleResult notFound() {
			return new ToggleResult(false, true, false, false, false, false);
		}

		public static ToggleResult invalidName() {
			return new ToggleResult(false, false, true, false, false, false);
		}

		public static ToggleResult ioError() {
			return new ToggleResult(false, false, false, true, false, false);
		}

		public static ToggleResult noChange(boolean value) {
			return new ToggleResult(true, false, false, false, value, value);
		}

		public boolean isUpdated() {
			return updated;
		}

		public boolean isNotFound() {
			return notFound;
		}

		public boolean isInvalidName() {
			return invalidName;
		}

		public boolean isIoError() {
			return ioError;
		}

		public boolean oldEnabled() {
			return oldEnabled;
		}

		public boolean newEnabled() {
			return newEnabled;
		}
	}
}
