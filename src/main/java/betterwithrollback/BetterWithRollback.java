package betterwithrollback;

import betterwithrollback.command.CommandRollback;
import betterwithrollback.config.Config;
import betterwithrollback.config.Data;
import melib.MelibCommands;
import melib.MelibServer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.net.command.CommandManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import turniplabs.halplibe.HalpLibe;

public class BetterWithRollback implements ModInitializer {

	public static final String MOD_ID = HalpLibe.registerMod("betterwithrollback", true);
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
	public static final boolean isServer = FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER;

	@Override
	public void onInitialize() {
		LOGGER.info("Better with Rollback initializing!");
		Data.MainConfig.reload();
		RollbackManager.onInit();
		MelibCommands.onServerRegister(BetterWithRollback::registerServerCommands);
		MelibServer.onStarted(BetterWithRollback::afterServerStart);
		MelibServer.onTick(RollbackManager::tick);
		LOGGER.info("Better with Rollback initialized!");
	}

	public static void registerServerCommands() {
		CommandManager.registerCommand(new CommandRollback());
	}

	public static void afterServerStart() {
		if (isServer) {
			//a zeroed timestamp would fire every timer immediately on first boot
			Config config = Data.MainConfig.config();
			config.lastSnapshot = correctTimeIfZERO(config.lastSnapshot);
			config.lastBackup = correctTimeIfZERO(config.lastBackup);
			config.lastSnapshotPrune = correctTimeIfZERO(config.lastSnapshotPrune);
			config.lastBackupPrune = correctTimeIfZERO(config.lastBackupPrune);
			Data.MainConfig.save();
		}
	}

	public static double correctTimeIfZERO(double d){
		if(d == 0.0d){
			return System.currentTimeMillis();
		}
		return d;
	}
}
