package betterwithrollback.config;

import betterwithrollback.BetterWithRollback;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import melib.config.JsonFile;
import net.fabricmc.loader.api.FabricLoader;

import java.io.File;

public class Data {

	public static Gson gson = new GsonBuilder().setPrettyPrinting().create();

	private static final String configDir = FabricLoader.getInstance().getConfigDir() + "/" + BetterWithRollback.MOD_ID;

	public static class MainConfig {

		private static final JsonFile<Config> FILE =
			new JsonFile<>(new File(configDir, "config.json"), gson, Config.class, Config::new);

		public static Config config(){
			return FILE.get();
		}
		public static void save(){
			FILE.save();
		}
		public static void reload(){
			FILE.reload();
		}
	}
}
