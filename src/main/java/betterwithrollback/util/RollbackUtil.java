package betterwithrollback.util;

import betterwithrollback.BetterWithRollback;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public class RollbackUtil {

	public static final long UNLIMITED = -1L;

	public static List<int[]> getChunkGridFromCorners(int x1, int z1, int x2, int z2){
		int minX = Math.min(x1, x2);
		int maxX = Math.max(x1, x2);
		int minZ = Math.min(z1, z2);
		int maxZ = Math.max(z1, z2);

		List<int[]> chunksInArea = new ArrayList<>();
		for (int x = minX; x <= maxX; ++x) {
			for (int z = minZ; z <= maxZ; ++z) {
				chunksInArea.add(new int[]{x, z});
			}
		}
		return chunksInArea;
	}

	/**
	 * Parses a human size such as "50GB", "512 mb" or "1024" (bytes).
	 * Returns {@link #UNLIMITED} for blank or unparseable input.
	 */
	public static long parseSize(String size) {
		if (size == null) return UNLIMITED;
		String s = size.trim().toUpperCase().replace("B", "").replace(" ", "");
		if (s.isEmpty()) return UNLIMITED;

		long multiplier = 1L;
		if (s.endsWith("K")) multiplier = 1024L;
		else if (s.endsWith("M")) multiplier = 1024L * 1024L;
		else if (s.endsWith("G")) multiplier = 1024L * 1024L * 1024L;
		else if (s.endsWith("T")) multiplier = 1024L * 1024L * 1024L * 1024L;

		if (multiplier != 1L) {
			s = s.substring(0, s.length() - 1);
		}

		try {
			double value = Double.parseDouble(s);
			if (value <= 0) return UNLIMITED;
			return (long) (value * multiplier);
		} catch (NumberFormatException e) {
			BetterWithRollback.LOGGER.error("Could not parse sizeLimit \"{}\", treating as unlimited", size);
			return UNLIMITED;
		}
	}

	public static String formatSize(long bytes) {
		if (bytes < 1024L) return bytes + "B";
		if (bytes < 1024L * 1024L) return String.format("%.1fKB", bytes / 1024.0);
		if (bytes < 1024L * 1024L * 1024L) return String.format("%.1fMB", bytes / (1024.0 * 1024.0));
		if (bytes < 1024L * 1024L * 1024L * 1024L) return String.format("%.2fGB", bytes / (1024.0 * 1024.0 * 1024.0));
		return String.format("%.2fTB", bytes / (1024.0 * 1024.0 * 1024.0 * 1024.0));
	}

	public static long sizeOf(File file) {
		if (file == null || !file.exists()) return 0L;
		if (file.isFile()) return file.length();
		long total = 0L;
		try (Stream<Path> walk = Files.walk(file.toPath())) {
			total = walk.filter(Files::isRegularFile).mapToLong(path -> {
				try {
					return Files.size(path);
				} catch (IOException e) {
					return 0L;
				}
			}).sum();
		} catch (IOException e) {
			BetterWithRollback.LOGGER.error("Could not measure size of {}", file, e);
		}
		return total;
	}

	/** Recursively copies a directory tree, skipping any file named in {@code exclude}. */
	public static int copyDirectory(File source, File target, String... exclude) throws IOException {
		int[] copied = {0};
		Path sourcePath = source.toPath();
		Path targetPath = target.toPath();

		try (Stream<Path> walk = Files.walk(sourcePath)) {
			List<Path> paths = new ArrayList<>();
			walk.forEach(paths::add);

			for (Path path : paths) {
				String name = path.getFileName() == null ? "" : path.getFileName().toString();
				boolean skip = false;
				for (String excluded : exclude) {
					if (name.equals(excluded)) {
						skip = true;
						break;
					}
				}
				if (skip) continue;

				Path destination = targetPath.resolve(sourcePath.relativize(path).toString());
				if (Files.isDirectory(path)) {
					Files.createDirectories(destination);
				} else {
					Files.createDirectories(destination.getParent());
					Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
					copied[0]++;
				}
			}
		}
		return copied[0];
	}

	public static int countFiles(File dir, String... exclude) {
		if (dir == null || !dir.exists()) return 0;
		try (Stream<Path> walk = Files.walk(dir.toPath())) {
			return (int) walk.filter(Files::isRegularFile).filter(path -> {
				String name = path.getFileName().toString();
				for (String excluded : exclude) {
					if (name.equals(excluded)) return false;
				}
				return true;
			}).count();
		} catch (IOException e) {
			return 0;
		}
	}

	/** Moves a file or whole directory, falling back to copy+delete across filesystems. */
	public static void move(File source, File target) throws IOException {
		Files.createDirectories(target.toPath().getParent());
		try {
			Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException atomicFailed) {
			if (source.isDirectory()) {
				copyDirectory(source, target);
			} else {
				Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
			}
			deleteRecursively(source);
		}
	}

	public static void deleteRecursively(File file) throws IOException {
		if (file == null || !file.exists()) return;
		if (file.isDirectory()) {
			try (Stream<Path> walk = Files.walk(file.toPath())) {
				walk.sorted(Comparator.reverseOrder()).forEach(path -> {
					try {
						Files.delete(path);
					} catch (IOException e) {
						BetterWithRollback.LOGGER.error("Could not delete file at Path: [{}]!", path, e);
					}
				});
			}
		} else {
			Files.delete(file.toPath());
		}
	}

	/** Captures are named "&lt;millis&gt; [date]"; the leading millis is the sort key. */
	public static long timestampOf(File capture) {
		try {
			return Long.parseLong(capture.getName().split(" ")[0]);
		} catch (NumberFormatException e) {
			return Long.MIN_VALUE;
		}
	}
}
