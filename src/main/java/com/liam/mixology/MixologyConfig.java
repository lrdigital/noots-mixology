package com.liam.mixology;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.Range;

@ConfigGroup(MixologyConfig.GROUP)
public interface MixologyConfig extends Config
{
	String GROUP = "noots-mixology";

	@ConfigItem(
		keyName = "targetReward",
		name = "Target reward",
		description = "The shop reward you are saving for. Order suggestions, digweed advice and the balance ratio all adapt to its mox/aga/lye price",
		position = 0
	)
	default MixologyReward targetReward()
	{
		return MixologyReward.ALDARIUM;
	}

	// key kept as goalAldarium for config compatibility; counts units of
	// whichever reward is targeted
	@Range(min = 1, max = 10000)
	@ConfigItem(
		keyName = "goalAldarium",
		name = "Reward goal",
		description = "How many of the target reward you want to buy (also editable in the side panel)",
		position = 1
	)
	default int goalAldarium()
	{
		return 100;
	}

	enum OptimizeMode
	{
		PER_POTION("Time (per potion)"),
		PER_BOARD("Per deposit");

		private final String label;

		OptimizeMode(String label)
		{
			this.label = label;
		}

		@Override
		public String toString()
		{
			return label;
		}
	}

	@ConfigItem(
		keyName = "optimizeMode",
		name = "Optimize for",
		description = "Time: maximize reward gain per potion made (boards reroll on deposit, so fast selective deposits win). Per deposit: maximize gain per board regardless of effort",
		position = 2
	)
	default OptimizeMode optimizeMode()
	{
		return OptimizeMode.PER_POTION;
	}

	@ConfigItem(
		keyName = "showOverlay",
		name = "Show order overlay",
		description = "Show the ranked-orders overlay while in the lab",
		position = 3
	)
	default boolean showOverlay()
	{
		return true;
	}

	@Range(min = 75, max = 250)
	@ConfigItem(
		keyName = "overlayScale",
		name = "Overlay scale %",
		description = "Size of the orders overlay and in-world labels (100 = default)",
		position = 4
	)
	default int overlayScale()
	{
		return 100;
	}

	@ConfigItem(
		keyName = "highlightDigweedSpawn",
		name = "Highlight digweed spawns",
		description = "Outline a digweed plant in the lab while it is ready to pick",
		position = 5
	)
	default boolean highlightDigweedSpawn()
	{
		return true;
	}

	@ConfigItem(
		keyName = "flashScreenDigweed",
		name = "Digweed screen flash",
		description = "Flash the screen when a digweed spawns, and again when its target potion shows up in the orders while you hold the digweed or an undeposited digweed potion",
		position = 6
	)
	default boolean flashScreenDigweed()
	{
		return true;
	}

	@ConfigItem(
		keyName = "flashDigweed",
		name = "Combine flash",
		description = "Flash the digweed and its target potion in your inventory when you hold both and can combine them",
		position = 7
	)
	default boolean flashDigweed()
	{
		return true;
	}

	@ConfigItem(
		keyName = "guideLevers",
		name = "Lever guidance",
		description = "Outline the levers for the next potion in their paste colours with remaining pull counts",
		position = 8
	)
	default boolean guideLevers()
	{
		return true;
	}

	@ConfigItem(
		keyName = "guideStations",
		name = "Station guidance",
		description = "Highlight the station needed by the next unprocessed potion in your inventory",
		position = 9
	)
	default boolean guideStations()
	{
		return true;
	}

	@ConfigItem(
		keyName = "guideQuickAction",
		name = "Quick-action flash",
		description = "Flash the agitator/alembic green when the speed-boost click window is open",
		position = 10
	)
	default boolean guideQuickAction()
	{
		return true;
	}

	@ConfigItem(
		keyName = "previewNextStep",
		name = "Next step preview",
		description = "Outline the next step in grey",
		position = 11
	)
	default boolean previewNextStep()
	{
		return true;
	}

	@ConfigItem(
		keyName = "showStationTicks",
		name = "Station ticks",
		description = "Show ticks left on each working station",
		position = 12
	)
	default boolean showStationTicks()
	{
		return true;
	}

	@ConfigItem(
		keyName = "remakeWrongPotions",
		name = "Remake wrong potions",
		description = "Guide a replacement for potions processed in the wrong station",
		position = 13
	)
	default boolean remakeWrongPotions()
	{
		return true;
	}
}
