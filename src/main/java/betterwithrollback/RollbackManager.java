package betterwithrollback;

import betterwithrollback.config.Config;
import betterwithrollback.config.Data;
import betterwithrollback.util.RollbackUtil;
import com.mojang.nbt.NbtIo;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import com.mojang.nbt.tags.CompoundTag;
import com.mojang.nbt.tags.ListTag;
import com.mojang.nbt.tags.Tag;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.block.entity.TileEntityDispatcher;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityDispatcher;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.net.command.TextFormatting;
import net.minecraft.core.net.packet.Packet;
import net.minecraft.core.net.packet.PacketBlockRegionUpdate;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkLoaderLegacy;
import net.minecraft.core.world.chunk.reader.ChunkReader;
import net.minecraft.core.world.chunk.reader.ChunkReaderLegacy;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion1;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion2;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion3;
import net.minecraft.core.world.save.LevelData;
import net.minecraft.core.world.save.mcregion.RegionFileCache;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.entity.player.PlayerServer;
import net.minecraft.server.world.WorldServer;
import org.jetbrains.annotations.Nullable;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;


public class RollbackManager {

	static final Set<Chunk> modifiedChunkQueue = new HashSet<>();

	public static boolean skipModifiedQueuing = false;

	public static boolean lock = false;

	public static final File rollbackDir = new File("./rollbackdata");
	public static File backupsDir = new File(rollbackDir, "backups");
	public static File snapshotsDir = new File(rollbackDir, "snapshots");
	/** Captures moved here by /rollback archive are never pruned and ignore the size budget. */
	public static final File archiveDir = new File(rollbackDir, "archived");
	public static final File archivedBackupsDir = new File(archiveDir, "backups");
	public static final File archivedSnapshotsDir = new File(archiveDir, "snapshots");

	private static final String SESSION_LOCK = "session.lock";

	public static File getWorldDir() {
		return new File(MinecraftServer.getInstance().getMinecraftDir(), MinecraftServer.getInstance().propertyManager.getStringProperty("level-name", "world"));
	}

	public static File getDimensionsDir() {
		return new File(getWorldDir(), "dimensions");
	}

	public static String captureName(long millis) {
		return millis + " [" + new SimpleDateFormat("MMM-dd-yyyy_HH.mm.ss").format(new Date(millis)) + "]";
	}

	// ------------------------------------------------------------------
	// Capture locations
	// ------------------------------------------------------------------

	public static File snapshotChunkDir(World world, int x, int z) {
		return new File(snapshotsDir, world.dimension.id + "/c[x." + x + "-z." + z + "]");
	}

	public static File archivedSnapshotChunkDir(World world, int x, int z) {
		return new File(archivedSnapshotsDir, world.dimension.id + "/c[x." + x + "-z." + z + "]");
	}

	/**
	 * Backups mirror the whole world folder, so the dimension lives under "dimensions/".
	 * Backups written before that change kept it at the root, so those are still honoured.
	 */
	public static File getBackupDimensionDir(File backupRoot, int dimensionId) {
		File modern = new File(backupRoot, "dimensions/" + dimensionId);
		if (modern.isDirectory()) {
			return modern;
		}
		return new File(backupRoot, String.valueOf(dimensionId));
	}

	public static File getRegionFileFromCoords(File dimensionDir, int x, int z) {
		return new File(new File(dimensionDir, "region"), "r." + (x >> 5) + "." + (z >> 5) + ".mcr");
	}

	/** Walks a region file back up to the backup folder it belongs to, in either layout. */
	public static @Nullable File getBackupRootFromRegionFile(File regionFile) {
		File regionDir = regionFile.getParentFile();
		if (regionDir == null) return null;
		File dimensionDir = regionDir.getParentFile();
		if (dimensionDir == null) return null;
		File parent = dimensionDir.getParentFile();
		if (parent == null) return null;
		return parent.getName().equals("dimensions") ? parent.getParentFile() : parent;
	}

	public static boolean isArchived(File capture) {
		String path = capture.getAbsolutePath().replace('\\', '/');
		return path.contains("/archived/") || capture.getName().contains("archived");
	}

	// ------------------------------------------------------------------
	// Rollback
	// ------------------------------------------------------------------

	public static void rollbackChunkFromBackup(Chunk chunk, File backupRoot) {
		File dimensionDir = getBackupDimensionDir(backupRoot, chunk.world.dimension.id);
		DataInputStream regionStream = RegionFileCache.getChunkInputStream(dimensionDir, chunk.pos.x, chunk.pos.z);

		if (regionStream == null) {return;}

		CompoundTag tag = null;
		try {
			tag = NbtIo.read(regionStream);
		} catch (IOException e) {
			BetterWithRollback.LOGGER.error("Failed to read NBT Data while reading Chunk {} from Backup {}", chunk, backupRoot);
		}
		if(tag != null){
			//region files wrap the chunk data in a "Level" compound; snapshots do not
			rollbackChunk(chunk, tag.getCompound("Level"));
		}
	}

	public static void saveChunk(World world, Chunk chunk) throws IOException {
		world.checkSessionLock();

		File chunkDir = snapshotChunkDir(world, chunk.pos.x, chunk.pos.z);
		chunkDir.mkdirs();
		File chunkFile = new File(chunkDir, captureName(System.currentTimeMillis()) + ".dat");

		if (chunkFile.exists()) {
			LevelData levelData = world.getLevelData();
			levelData.setSizeOnDisk(levelData.getSizeOnDisk() - chunkFile.length());
		}

		try {
			File tmpChunkFile = new File(chunkDir, "tmp_chunk.dat");
			CompoundTag chunkDataTag = new CompoundTag();
			ChunkLoaderLegacy.storeChunkInCompound(chunk, world, chunkDataTag);
			OutputStream fileStream = Files.newOutputStream(tmpChunkFile.toPath());
			NbtIo.writeCompressed(chunkDataTag, fileStream);
			fileStream.close();
			if (chunkFile.exists()) {
				chunkFile.delete();
			}
			tmpChunkFile.renameTo(chunkFile);
			LevelData levelData = world.getLevelData();
			levelData.setSizeOnDisk(levelData.getSizeOnDisk() + chunkFile.length());
		} catch (Exception exception) {
			exception.printStackTrace();
		}
	}

	/**
	 * Mirrors ChunkLoaderLegacy's own (private) reader lookup. If BTA ever adds a
	 * ChunkReaderVersion4, captures written by that version fall through to the legacy
	 * reader here and load as garbage - this switch must be updated alongside the game.
	 */
	public static ChunkReader getChunkReaderByVersion(World world, CompoundTag tag, int version) {
		switch (version) {
			case 1: {
				return new ChunkReaderVersion1(tag);
			}
			case 2: {
				return new ChunkReaderVersion2(tag);
			}
			case 3: {
				return new ChunkReaderVersion3(tag);
			}
		}
		return new ChunkReaderLegacy(tag);
	}

	public static void rollbackChunk(Chunk chunk, CompoundTag tag){
		ListTag tileEntityListTag;
		ListTag entityListTag;
		int version = tag.getIntegerOrDefault("Version", -1);
		ChunkReader reader = getChunkReaderByVersion(chunk.world, tag, version);

		for (TileEntity existing : new ArrayList<>(chunk.tileEntityMap.values())) {
			chunk.removeTileEntity(existing);
		}

		chunk.heightMap = reader.getHeightMap();
		chunk.averageBlockHeight = reader.getAverageBlockHeight();
		chunk.isTerrainPopulated = reader.getIsTerrainPopulated();
		chunk.temperature = reader.getTemperatureMap();
		chunk.humidity = reader.getHumidityMap();
		Int2ObjectMap<String> biomeRegistry = reader.getBiomeRegistry();
		for (int i = 0; i < 16; ++i) {
			ChunkLoaderLegacy.loadChunkSectionFromCompound(chunk.getSection(i), reader, biomeRegistry);
		}
		if (chunk.heightMap == null) {
			chunk.heightMap = new short[256];
			chunk.recalcHeightmapAndLightmap();
		}
		if (chunk.temperature == null || chunk.temperature.length == 0) {
			chunk.temperature = new double[256];
			Arrays.fill(chunk.temperature, Double.NEGATIVE_INFINITY);
		}
		if (chunk.humidity == null || chunk.humidity.length == 0) {
			chunk.humidity = new double[256];
			Arrays.fill(chunk.humidity, Double.NEGATIVE_INFINITY);
		}
		if ((entityListTag = tag.getList("Entities")) != null) {
			for (Tag<?> entityTagBase : entityListTag) {
				if (!(entityTagBase instanceof CompoundTag)) continue;
				CompoundTag entityTag = (CompoundTag)entityTagBase;
				Entity entity = EntityDispatcher.getInstance().createEntityFromNBT(entityTag, chunk.world);
				chunk.hasEntities = true;
				if (entity == null) continue;
				chunk.addEntity(entity);
				chunk.world.entityJoinedWorld(entity);
			}
		}
		if ((tileEntityListTag = tag.getList("TileEntities")) != null) {
			for (Tag<?> tileEntityTagBase : tileEntityListTag) {
				TileEntity tileEntity;
				if (!(tileEntityTagBase instanceof CompoundTag) || (tileEntity = TileEntityDispatcher.createAndLoadEntity((CompoundTag)tileEntityTagBase)) == null) continue;
				chunk.addTileEntity(tileEntity);
			}
		}

		for (TileEntity tileEntity : chunk.tileEntityMap.values()) {
			Packet descriptionPacket = tileEntity.getDescriptionPacket();
			if (descriptionPacket != null) {
				MinecraftServer.getInstance().playerList.sendPacketToAllPlayersInDimension(descriptionPacket, chunk.world.dimension.id);
			}
		}
	}

	public static void onInit(){
		rollbackDir.mkdirs();
		backupsDir.mkdirs();
		snapshotsDir.mkdirs();
		archivedBackupsDir.mkdirs();
		archivedSnapshotsDir.mkdirs();
	}

	// ------------------------------------------------------------------
	// Capturing
	// ------------------------------------------------------------------

	/** Flushes every dimension to disk so the copied files are a coherent world. Server thread only. */
	private static void flushWorldsToDisk() {
		for (WorldServer world : MinecraftServer.getInstance().dimensionWorlds.values()) {
			try {
				world.saveWorld(true, null, world.dimension == Dimension.OVERWORLD);
				world.checkLock();
			} catch (Exception e) {
				BetterWithRollback.LOGGER.error("Failed to flush dimension {} before backup", world.dimension.id, e);
			}
		}
	}

	public static void takeBackup(){
		if(lock){
			return;
		}
		lock = true;

		//must happen on the server thread, before the copying thread starts
		flushWorldsToDisk();

		new Thread(() -> {
			try {
				File worldDir = getWorldDir();
				File thisBackupDir = new File(backupsDir, captureName(System.currentTimeMillis()));

				if (!worldDir.isDirectory()) {
					BetterWithRollback.LOGGER.error("World dir {} does not exist, skipping backup", worldDir);
					return;
				}

				long startTime = System.currentTimeMillis();
				int totalFiles = RollbackUtil.countFiles(worldDir, SESSION_LOCK);
				MinecraftServer.getInstance().playerList.sendChatMessageToAllOps(String.format("%sStarting Backup of all %s files!", TextFormatting.GRAY, totalFiles));

				int copied;
				try {
					copied = RollbackUtil.copyDirectory(worldDir, thisBackupDir, SESSION_LOCK);
				} catch (IOException e) {
					BetterWithRollback.LOGGER.error("Backup failed while copying {} to {}", worldDir, thisBackupDir, e);
					MinecraftServer.getInstance().playerList.sendChatMessageToAllOps(TextFormatting.RED + "Backup failed! (See server log)");
					return;
				}

				MinecraftServer.getInstance().playerList.sendChatMessageToAllOps(String.format("%sFinished Backup of all %s files in %.3f seconds", TextFormatting.GRAY, copied, (System.currentTimeMillis() - startTime)/1000f));
			} finally {
				lock = false;
			}
		}).start();
	}

	public static void queueModifiedChunk(Chunk chunk){
		modifiedChunkQueue.add(chunk);
	}

	public static void takeSnapshot(){
		if(lock){
			return;
		}
		lock = true;
		List<Chunk> tempModifiedChunkQueue = new ArrayList<>(modifiedChunkQueue);
		modifiedChunkQueue.clear();

		new Thread(() -> {
			try {
				int completedFiles = 0;
				long startTime, lastMessage;
				startTime = lastMessage = System.currentTimeMillis();
				MinecraftServer.getInstance().playerList.sendChatMessageToAllOps(String.format("%sStarting Snapshot of all %s modified chunks!", TextFormatting.GRAY, tempModifiedChunkQueue.size()));
				for (Chunk chunk : tempModifiedChunkQueue){
					try {
						saveChunk(chunk.world, chunk);
					} catch (IOException e) {
						BetterWithRollback.LOGGER.error("Chunk [x:{}, z:{}] Failed to Save During Snapshot!", chunk.pos.x, chunk.pos.z);
					}

					completedFiles++;
					if (System.currentTimeMillis() - lastMessage > 500) {
						lastMessage = System.currentTimeMillis();
						MinecraftServer.getInstance().playerList.sendChatMessageToAllOps( String.format("%s%.2f%% complete", TextFormatting.GRAY, ((float)completedFiles/tempModifiedChunkQueue.size()) * 100f));
					}
				}
				MinecraftServer.getInstance().playerList.sendChatMessageToAllOps(String.format("%sFinished Snapshot of all %s modified chunks in %.3f seconds", TextFormatting.GRAY, tempModifiedChunkQueue.size(), (System.currentTimeMillis() - startTime)/1000f));
			} finally {
				lock = false;
			}
		}).start();
	}

	// ------------------------------------------------------------------
	// Archiving
	// ------------------------------------------------------------------

	/**
	 * Moves a capture into the archive, where pruning and the size budget ignore it.
	 * For a backup, the whole backup folder moves, not just the region file clicked.
	 * Returns the archived location, or null if it was already archived.
	 */
	public static @Nullable File archiveCapture(World world, File capture) throws IOException {
		if (isArchived(capture)) return null;

		if (capture.getName().endsWith(".dat")) {
			//snapshots/<dim>/c[..]/<name>.dat -> archived/snapshots/<dim>/c[..]/<name>.dat
			File chunkDir = capture.getParentFile();
			File target = new File(new File(archivedSnapshotsDir, String.valueOf(world.dimension.id)), chunkDir.getName() + "/" + capture.getName());
			RollbackUtil.move(capture, target);
			return target;
		}

		File backupRoot = getBackupRootFromRegionFile(capture);
		if (backupRoot == null || !backupRoot.isDirectory()) return null;
		File target = new File(archivedBackupsDir, backupRoot.getName());
		RollbackUtil.move(backupRoot, target);
		return target;
	}

	/** Moves an archived capture back where automatic pruning can reach it again. */
	public static @Nullable File unarchiveCapture(World world, File capture) throws IOException {
		if (!isArchived(capture)) return null;

		if (capture.getName().endsWith(".dat")) {
			File chunkDir = capture.getParentFile();
			File target = new File(new File(snapshotsDir, String.valueOf(world.dimension.id)), chunkDir.getName() + "/" + capture.getName());
			RollbackUtil.move(capture, target);
			return target;
		}

		File backupRoot = getBackupRootFromRegionFile(capture);
		if (backupRoot == null || !backupRoot.isDirectory()) return null;
		File target = new File(backupsDir, backupRoot.getName());
		RollbackUtil.move(backupRoot, target);
		return target;
	}

	// ------------------------------------------------------------------
	// Pruning
	// ------------------------------------------------------------------

	private static List<File> listNewestFirst(File dir, boolean wantDirectories) {
		File[] children = dir.listFiles();
		if (children == null) return new ArrayList<>();
		List<File> list = new ArrayList<>();
		for (File child : children) {
			if (child.isDirectory() != wantDirectories) continue;
			if (RollbackUtil.timestampOf(child) == Long.MIN_VALUE) continue; //not a capture
			list.add(child);
		}
		list.sort((a, b) -> Long.compare(RollbackUtil.timestampOf(b), RollbackUtil.timestampOf(a)));
		return list;
	}

	private static void delete(File capture) {
		try {
			RollbackUtil.deleteRecursively(capture);
		} catch (IOException e) {
			BetterWithRollback.LOGGER.error("Failed to prune capture {}", capture, e);
		}
	}

	/**
	 * Trims a newest-first capture list down to {@code limit}, never touching the newest
	 * {@code immune} entries. Thins by removing every other eligible capture first so old
	 * history gets coarser rather than vanishing, then drops the oldest if still over.
	 */
	static int enforceCountLimit(List<File> capturesNewestFirst, int immune, int limit) {
		if (limit <= 0) return 0;

		int total = capturesNewestFirst.size();
		if (total <= limit) return 0;

		int protectedCount = Math.max(0, Math.min(immune, total));
		List<File> eligible = new ArrayList<>(capturesNewestFirst.subList(protectedCount, total));
		int deleted = 0;

		//pass 1: thin the eligible tail, keeping a spread across time
		while (total > limit && eligible.size() > 1) {
			List<File> survivors = new ArrayList<>();
			boolean deletedAny = false;
			for (int i = 0; i < eligible.size(); i++) {
				if (i % 2 == 1 && total > limit) {
					delete(eligible.get(i));
					total--;
					deleted++;
					deletedAny = true;
				} else {
					survivors.add(eligible.get(i));
				}
			}
			eligible = survivors;
			if (!deletedAny) break;
		}

		//pass 2: still over budget, drop oldest first
		while (total > limit && !eligible.isEmpty()) {
			delete(eligible.remove(eligible.size() - 1));
			total--;
			deleted++;
		}

		return deleted;
	}

	/** Every snapshot and backup that automatic pruning is allowed to delete, oldest first. */
	private static List<File> collectPrunableCaptures() {
		Config config = Data.MainConfig.config();
		List<File> prunable = new ArrayList<>();

		File[] dimensions = snapshotsDir.listFiles();
		if (dimensions != null) {
			for (File dimension : dimensions) {
				if (!dimension.isDirectory()) continue;
				File[] chunks = dimension.listFiles();
				if (chunks == null) continue;
				for (File chunk : chunks) {
					if (!chunk.isDirectory()) continue;
					List<File> snapshots = listNewestFirst(chunk, false);
					for (int i = config.snapshotsImmune; i < snapshots.size(); i++) {
						prunable.add(snapshots.get(i));
					}
				}
			}
		}

		List<File> backups = listNewestFirst(backupsDir, true);
		for (int i = config.backupsImmune; i < backups.size(); i++) {
			prunable.add(backups.get(i));
		}

		prunable.sort(Comparator.comparingLong(RollbackUtil::timestampOf));
		return prunable;
	}

	/** Current disk usage of snapshots + backups. The archive is deliberately excluded. */
	public static long getTrackedSize() {
		return RollbackUtil.sizeOf(snapshotsDir) + RollbackUtil.sizeOf(backupsDir);
	}

	/** Deletes oldest prunable captures until the tracked size fits the configured budget. */
	public static int enforceSizeLimit() {
		long limit = RollbackUtil.parseSize(Data.MainConfig.config().sizeLimit);
		if (limit == RollbackUtil.UNLIMITED) return 0;

		long size = getTrackedSize();
		if (size <= limit) return 0;

		int deleted = 0;
		for (File capture : collectPrunableCaptures()) {
			if (size <= limit) break;
			long captureSize = RollbackUtil.sizeOf(capture);
			delete(capture);
			size -= captureSize;
			deleted++;
		}

		if (size > limit) {
			BetterWithRollback.LOGGER.warn("rollbackdata is {} which is still over the {} size limit; the newest immune captures and the archive cannot be pruned.",
				RollbackUtil.formatSize(size), Data.MainConfig.config().sizeLimit);
		}
		return deleted;
	}

	public static void pruneSnapshots(){
		if(lock){
			return;
		}
		lock = true;
		new Thread(() -> {
			try {
				Config config = Data.MainConfig.config();
				int deleted = 0;

				File[] dimensions = snapshotsDir.listFiles();
				if (dimensions != null) {
					for (File dimension : dimensions) {
						if (!dimension.isDirectory()) {continue;}
						File[] chunks = dimension.listFiles();
						if (chunks == null) {continue;}

						for (File chunk : chunks) {
							if (!chunk.isDirectory()) {continue;}
							deleted += enforceCountLimit(listNewestFirst(chunk, false), config.snapshotsImmune, config.snapshotsLimit);
						}
					}
				}

				deleted += enforceSizeLimit();
				BetterWithRollback.LOGGER.info("Pruned {} snapshot(s). rollbackdata is now {}", deleted, RollbackUtil.formatSize(getTrackedSize()));
			} finally {
				lock = false;
			}
		}).start();
	}

	public static void pruneBackups(){
		if(lock){
			return;
		}
		lock = true;
		new Thread(() -> {
			try {
				Config config = Data.MainConfig.config();
				int deleted = enforceCountLimit(listNewestFirst(backupsDir, true), config.backupsImmune, config.backupsLimit);

				deleted += enforceSizeLimit();
				BetterWithRollback.LOGGER.info("Pruned {} backup(s). rollbackdata is now {}", deleted, RollbackUtil.formatSize(getTrackedSize()));
			} finally {
				lock = false;
			}
		}).start();
	}

	// ------------------------------------------------------------------
	// Capture listing
	// ------------------------------------------------------------------

	private static void addSnapshots(Map<Long, File> captures, File chunkDir) {
		File[] snapshots = chunkDir.listFiles();
		if (snapshots == null) return;
		for (File snapshot : snapshots) {
			if (!snapshot.isFile()) continue;
			long timestamp = RollbackUtil.timestampOf(snapshot);
			if (timestamp == Long.MIN_VALUE) continue;
			captures.putIfAbsent(timestamp, snapshot);
		}
	}

	private static void addBackups(Map<Long, File> captures, File backupsRoot, World world, int x, int z) {
		File[] backups = backupsRoot.listFiles();
		if (backups == null) return;
		for (File backup : backups) {
			if (!backup.isDirectory()) continue;
			long timestamp = RollbackUtil.timestampOf(backup);
			if (timestamp == Long.MIN_VALUE) continue;
			File regionFile = getRegionFileFromCoords(getBackupDimensionDir(backup, world.dimension.id), x, z);
			//a backup only covers this chunk if it actually holds the region file
			if (!regionFile.isFile()) continue;
			captures.putIfAbsent(timestamp, regionFile);
		}
	}

	/** All captures covering a chunk - snapshots and backups, archived or not - newest first. */
	public static LinkedHashMap<Long, File> getSortedCaptures(World world, int x, int z){
		Map<Long, File> capturesHashmap = new HashMap<>();

		addSnapshots(capturesHashmap, snapshotChunkDir(world, x, z));
		addSnapshots(capturesHashmap, archivedSnapshotChunkDir(world, x, z));
		addBackups(capturesHashmap, backupsDir, world, x, z);
		addBackups(capturesHashmap, archivedBackupsDir, world, x, z);

		List<Map.Entry<Long, File>> entries = new ArrayList<>(capturesHashmap.entrySet());
		entries.sort(Map.Entry.<Long, File>comparingByKey().reversed());

		LinkedHashMap<Long, File> sorted = new LinkedHashMap<>();
		for (Map.Entry<Long, File> entry : entries) {
			sorted.put(entry.getKey(), entry.getValue());
		}
		return sorted;
	}

	public static void rollbackChunkArea(PlayerServer sender, List<int[]> chunkGrid, Map.Entry<Long, File> primaryCapture){
		for(int[] chunkCoords : chunkGrid) {
			Map<Long, File> captures = getSortedCaptures(sender.world, chunkCoords[0], chunkCoords[1]);
			Map.Entry<Long, File> closestCapture = getClosestCapture(primaryCapture, captures);

			//chunks in the area with no capture at all are left untouched
			if (closestCapture == null) {
				continue;
			}

			for (Entity entity : sender.world.getLoadedEntityList()) {
				if (entity.chunkCoordX == chunkCoords[0] && entity.chunkCoordZ == chunkCoords[1]) {
					if (!(entity instanceof Player)) {
						entity.remove();
					}
				}
			}

			if (closestCapture.getValue().getName().endsWith(".dat")) {
				try {
					Chunk chunk = sender.world.getChunkFromChunkCoords(chunkCoords[0], chunkCoords[1]);
					CompoundTag tag = NbtIo.readCompressed(Files.newInputStream(closestCapture.getValue().toPath()));
					rollbackChunk(chunk, tag);
				} catch (IOException e) {
					BetterWithRollback.LOGGER.error("IOException occurred trying to read compressed data from Chunk File: {}", closestCapture.getValue(), e);
					continue;
				}
			} else {
				File backupRoot = getBackupRootFromRegionFile(closestCapture.getValue());
				if (backupRoot == null) continue;
				rollbackChunkFromBackup(sender.world.getChunkFromChunkCoords(chunkCoords[0], chunkCoords[1]), backupRoot);
			}

			MinecraftServer.getInstance().playerList.sendPacketToAllPlayersInDimension(new PacketBlockRegionUpdate(chunkCoords[0] * 16, 0, chunkCoords[1] * 16, 16, 256, 16, sender.world), sender.world.dimension.id);
		}
		sender.usePersonalCraftingInventory();
	}

	/**
	 * Picks the capture nearest in time to the one the player chose, preferring the
	 * newest capture at or before it so an area rolls back to a consistent moment.
	 */
	private static Map.@Nullable Entry<Long, File> getClosestCapture(Map.Entry<Long, File> primaryCapture, Map<Long, File> captures) {
		long timeOfPrimaryCapture = primaryCapture.getKey();
		long oldestLowestDifference = Long.MAX_VALUE;
		long lowestDifference = Long.MAX_VALUE;
		Map.Entry<Long, File> closestCapture = null;
		Map.Entry<Long, File> oldestClosestCapture = null;

		for(Map.Entry<Long, File> capture : captures.entrySet()){
			long timeOfCapture = capture.getKey();
			long difference = Math.abs(timeOfPrimaryCapture - timeOfCapture);
			if(timeOfCapture <= timeOfPrimaryCapture){
				if(difference < oldestLowestDifference){
					oldestLowestDifference = difference;
					oldestClosestCapture = capture;
				}
			} else {
				if(difference < lowestDifference){
					lowestDifference = difference;
					closestCapture = capture;
				}
			}
		}

		if(oldestClosestCapture != null) {
			closestCapture = oldestClosestCapture;
		}
		return closestCapture;
	}

	public static void tick() {
		Config config = Data.MainConfig.config();

		double systemTime = System.currentTimeMillis();
		double difference = (systemTime - config.lastSnapshot);
		if(!lock && config.snapshotsEnabled && difference >= config.timeBetweenSnapshots * 1000){
			takeSnapshot();
			config.lastSnapshot = System.currentTimeMillis();
			Data.MainConfig.save();
		}

		if(!lock && config.backupsEnabled && System.currentTimeMillis() - config.lastBackup >= config.timeBetweenBackups * 60 * 60 * 1000){
			takeBackup();
			config.lastBackup = System.currentTimeMillis();
			Data.MainConfig.save();
		}

		if(!lock && config.backupsEnabled && System.currentTimeMillis() - config.lastBackupPrune >= config.timeBetweenBackupPruning * 60 * 60 * 1000){
			pruneBackups();
			config.lastBackupPrune = System.currentTimeMillis();
			Data.MainConfig.save();
		}

		if(!lock && config.snapshotsEnabled && System.currentTimeMillis() - config.lastSnapshotPrune >= config.timeBetweenSnapshotPruning * 60 * 60 * 1000){
			pruneSnapshots();
			config.lastSnapshotPrune = System.currentTimeMillis();
			Data.MainConfig.save();
		}
	}
}
