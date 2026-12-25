package org.example.backend.util;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.example.backend.model.enums.FileCategory;

public final class DiffFileClassifier {

	private static final Set<String> LOCKFILE_BASENAMES = Set.of(
			"package-lock.json",
			"npm-shrinkwrap.json",
			"yarn.lock",
			"pnpm-lock.yaml",
			"bun.lock",
			"bun.lockb",
			"composer.lock",
			"cargo.lock",
			"gemfile.lock",
			"poetry.lock",
			"uv.lock",
			"pipfile.lock",
			"go.sum",
			"gradle.lockfile"
	);

	private static final Set<String> EXCLUDED_PATH_SEGMENTS = Set.of(
			"node_modules",
			"vendor",
			"bower_components",
			"third_party",
			"dist",
			"build",
			"target",
			"out",
			".next",
			".nuxt",
			"coverage",
			"__generated__",
			"generated"
	);

	private static final Set<String> GENERATED_FILE_SUFFIXES = Set.of(
			".min.js",
			".min.css",
			".min.mjs",
			".min.cjs",
			".map",
			".pb.go",
			".g.dart"
	);

	private static final Set<String> BINARY_EXTENSIONS = Set.of(
			".png", ".jpg", ".jpeg", ".gif", ".webp", ".ico", ".bmp", ".tiff", ".svgz",
			".mp3", ".mp4", ".wav", ".avi", ".mov", ".webm", ".pdf",
			".woff", ".woff2", ".ttf", ".otf", ".eot",
			".zip", ".tar", ".gz", ".bz2", ".7z", ".rar", ".jar", ".war", ".ear",
			".class", ".exe", ".dll", ".so", ".dylib", ".bin", ".dat", ".wasm",
			".pyc", ".pyo", ".o", ".obj", ".a", ".lib",
			".xlsx", ".xls", ".docx", ".doc", ".pptx", ".ppt", ".sqlite", ".sqlite3", ".db"
	);

	private static final Set<String> EXPLICIT_CONFIG_BASENAMES = Set.of(
			"pom.xml",
			"build.gradle",
			"build.gradle.kts",
			"settings.gradle",
			"settings.gradle.kts",
			"gradle.properties",
			"package.json",
			"tsconfig.json",
			"vite.config.js",
			"vite.config.ts",
			"dockerfile",
			"docker-compose.yml",
			"docker-compose.yaml",
			"compose.yml",
			"compose.yaml",
			".env.example"
	);

	private static final Set<String> GENERAL_CONFIG_EXTENSIONS = Set.of(
			".properties",
			".yml",
			".yaml",
			".toml",
			".ini"
	);

	private static final Set<String> SOURCE_EXTENSIONS = Set.of(
			".java", ".kt", ".groovy",
			".js", ".jsx", ".ts", ".tsx", ".mjs", ".cjs",
			".vue", ".svelte", ".css", ".scss", ".html",
			".sql",
			".py", ".go", ".rs", ".cs", ".php", ".rb",
			".c", ".cpp", ".h", ".hpp",
			".sh", ".ps1"
	);

	private static final Pattern MIGRATION_BASENAME_PATTERN = Pattern.compile(
			"^(?:v\\d+__.*\\.sql|r__.*\\.sql|.*migration.*\\.sql)$"
	);

	private static final Pattern APP_CONFIG_BASENAME_PATTERN = Pattern.compile(
			"^(?:application(?:-[^.]+)?|bootstrap)\\.(?:properties|yml|yaml)$"
	);

	private static final Pattern TEST_BASENAME_PATTERN = Pattern.compile(
			"^(?:.*(?:tests?|it|spec)\\.java|.*\\.(?:test|spec)\\.(?:js|jsx|ts|tsx|mjs|cjs))$"
	);

	private DiffFileClassifier() {
	}

	public static String normalizePath(String filename) {
		if (filename == null) {
			return "";
		}
		return filename.replace('\\', '/');
	}

	public static boolean isExcluded(String normalizedPath) {
		String lowerPath = lower(normalizedPath);
		String baseName = extractBaseName(lowerPath);

		if (LOCKFILE_BASENAMES.contains(baseName)) {
			return true;
		}
		if (hasExcludedDirectorySegment(lowerPath)) {
			return true;
		}
		for (String suffix : GENERATED_FILE_SUFFIXES) {
			if (lowerPath.endsWith(suffix)) {
				return true;
			}
		}
		for (String extension : BINARY_EXTENSIONS) {
			if (lowerPath.endsWith(extension)) {
				return true;
			}
		}
		return false;
	}

	public static FileCategory classify(String normalizedPath) {
		String lowerPath = lower(normalizedPath);
		String baseName = extractBaseName(lowerPath);

		if (isMigration(lowerPath, baseName)
				|| EXPLICIT_CONFIG_BASENAMES.contains(baseName)
				|| lowerPath.startsWith(".github/workflows/")) {
			return FileCategory.MIGRATION_OR_CONFIG;
		}

		boolean inTestPath = isRecognizedTestPath(lowerPath);
		if (inTestPath || TEST_BASENAME_PATTERN.matcher(baseName).matches()) {
			return FileCategory.TEST;
		}

		if (APP_CONFIG_BASENAME_PATTERN.matcher(baseName).matches()
				|| hasAnyExtension(lowerPath, GENERAL_CONFIG_EXTENSIONS)) {
			return FileCategory.MIGRATION_OR_CONFIG;
		}

		if (hasAnyExtension(lowerPath, SOURCE_EXTENSIONS)) {
			return FileCategory.SOURCE;
		}

		return FileCategory.OTHER;
	}

	private static boolean isMigration(String lowerPath, String baseName) {
		return lowerPath.startsWith("db/migration/")
				|| lowerPath.contains("/db/migration/")
				|| MIGRATION_BASENAME_PATTERN.matcher(baseName).matches();
	}

	private static boolean isRecognizedTestPath(String lowerPath) {
		return lowerPath.startsWith("src/test/")
				|| lowerPath.contains("/src/test/")
				|| lowerPath.startsWith("__tests__/")
				|| lowerPath.contains("/__tests__/")
				|| lowerPath.startsWith("tests/")
				|| lowerPath.contains("/tests/");
	}

	private static boolean hasExcludedDirectorySegment(String lowerPath) {
		int lastSlash = lowerPath.lastIndexOf('/');
		if (lastSlash <= 0) {
			return false;
		}
		String directoryPart = lowerPath.substring(0, lastSlash);
		for (String segment : directoryPart.split("/")) {
			if (EXCLUDED_PATH_SEGMENTS.contains(segment)) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasAnyExtension(String lowerPath, Set<String> extensions) {
		for (String extension : extensions) {
			if (lowerPath.endsWith(extension)) {
				return true;
			}
		}
		return false;
	}

	private static String extractBaseName(String lowerPath) {
		int lastSlash = lowerPath.lastIndexOf('/');
		return lastSlash >= 0 ? lowerPath.substring(lastSlash + 1) : lowerPath;
	}

	private static String lower(String value) {
		return value == null ? "" : value.toLowerCase(Locale.ROOT);
	}
}
