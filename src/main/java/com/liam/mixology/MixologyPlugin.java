package com.liam.mixology;

import com.google.inject.Provides;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import javax.inject.Inject;
import javax.inject.Provider;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Player;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.DecorativeObjectDespawned;
import net.runelite.api.events.DecorativeObjectSpawned;
import net.runelite.api.events.GameObjectDespawned;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GraphicsObjectCreated;
import net.runelite.api.events.GroundObjectDespawned;
import net.runelite.api.events.GroundObjectSpawned;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpotanimID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;

/**
 * Mastering Mixology optimizer: ranks the current orders by how much each
 * potion raises the minimum of the resin-to-cost ratios for the selected
 * shop reward, recommends the digweed target, and tracks goal progress
 * with a session-rate ETA. Reads client-side state only (varbits, varps,
 * the inventory, and the lab's scene objects); nothing is automated.
 */
@Slf4j
@PluginDescriptor(
	name = "Noot's Mixology",
	description = "Order picking, lab step guidance, digweed alerts and reward tracking for Mastering Mixology, tuned to the price of the reward you are saving for",
	tags = {"mixology", "mastering", "herblore", "minigame", "aldarium", "varlamore", "potion", "orders", "digweed", "resin", "helper", "skilling"}
)
public class MixologyPlugin extends Plugin
{
	private static final int[] TYPE_VARBITS = {
		VarbitID.MM_LAB_ORDER_1_TYPE, VarbitID.MM_LAB_ORDER_2_TYPE, VarbitID.MM_LAB_ORDER_3_TYPE,
	};
	private static final int[] MODIFIER_VARBITS = {
		VarbitID.MM_LAB_ORDER_1_MODIFIER, VarbitID.MM_LAB_ORDER_2_MODIFIER, VarbitID.MM_LAB_ORDER_3_MODIFIER,
	};
	// one per herb spot, same corner order as MixologyObjects.HERB_SPOTS
	private static final int[] HERB_VARBITS = {
		VarbitID.MM_HERB_READY_1, VarbitID.MM_HERB_READY_2,
		VarbitID.MM_HERB_READY_3, VarbitID.MM_HERB_READY_4,
	};
	private static final int LAB_REGION = 5521;
	private static final Color FLASH_DIGWEED = new Color(255, 220, 60);
	private static final Color FLASH_ORDERED = new Color(0, 220, 90);

	@Inject
	private Client client;

	@Inject
	private MixologyConfig config;

	@Inject
	private MixologyState state;

	@Inject
	private MixologyOverlay overlay;

	@Inject
	private DigweedFlashOverlay digweedOverlay;

	@Inject
	private MixologyLabOverlay labOverlay;

	@Inject
	private HdWorldMarkers hdWorldMarkers;

	@Inject
	private MixologyScreenFlashOverlay screenFlashOverlay;

	@Inject
	private MixologyObjects labObjects;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private Provider<MixologyPanel> panelProvider;

	private MixologyPanel panel;
	private NavigationButton navButton;
	private final int[] lastSignals = new int[9];
	private boolean signalsPrimed;

	private final List<Integer> inventoryItems = new ArrayList<>();
	private final java.util.Set<Integer> warnedItemIds = new java.util.HashSet<>();
	private int flashStationId;
	private int flashStartProgress;
	private int flashStartSkillshot;
	private int flashWindow;
	private boolean warnedMixerValues;
	private boolean warnedHerbSignals;
	private boolean wasHerbReady;
	private boolean wasTargetAttention;
	/**
	 * The held digweed was combined into a potion (it left the inventory
	 * inside the lab), so keep watching for its target order.
	 */
	private boolean digweedArmed;
	// collected potion, ignored until the vessel varbit clears
	private int collectedVessel;
	// last potion per station, and whether it was the wrong station
	private final int[] stationPotions = new int[3];
	private final boolean[] stationWrong = new boolean[3];
	private final java.util.Map<MixPotion, Integer> wrongFinished = new java.util.HashMap<>();
	private int nearestBusyStation;
	private boolean atBusyStation;

	private static boolean take(java.util.Map<MixPotion, Integer> counts, MixPotion p)
	{
		Integer have = counts.get(p);
		if (have == null || have <= 0)
		{
			return false;
		}
		counts.put(p, have - 1);
		return true;
	}

	/**
	 * @return the station object id holding this potion (consuming the
	 * entry), or 0.
	 */
	private static int takeStation(List<int[]> stationContents, MixPotion p)
	{
		for (java.util.Iterator<int[]> it = stationContents.iterator(); it.hasNext(); )
		{
			int[] entry = it.next();
			if (entry[1] == p.ordinal())
			{
				it.remove();
				return entry[0];
			}
		}
		return 0;
	}

	private void trackProcessing(int slot, int station, int value)
	{
		int last = stationPotions[slot];
		stationPotions[slot] = value;
		if (last == 0 && value != 0)
		{
			MixPotion p = MixPotion.fromVarbit(value);
			stationWrong[slot] = p != null && !isOrdered(p, station);
		}
		else if (last != 0 && value == 0 && stationWrong[slot])
		{
			stationWrong[slot] = false;
			MixPotion p = MixPotion.fromVarbit(last);
			if (p != null)
			{
				wrongFinished.merge(p, 1, Integer::sum);
				log.debug("{} was processed in the wrong station", p);
			}
		}
	}

	private boolean isOrdered(MixPotion potion, int station)
	{
		for (MixologyState.Order order : state.getOrders())
		{
			if (order.getPotion() == potion && MixologyObjects.stationForModifier(order.getModifier()) == station)
			{
				return true;
			}
		}
		return false;
	}

	private void findNearestBusyStation(List<int[]> stationContents)
	{
		nearestBusyStation = 0;
		atBusyStation = false;
		Player player = client.getLocalPlayer();
		if (player == null)
		{
			return;
		}
		WorldPoint at = player.getWorldLocation();
		int nearestDistance = Integer.MAX_VALUE;
		for (int[] entry : stationContents)
		{
			net.runelite.api.TileObject station = labObjects.get(entry[0]);
			if (station == null)
			{
				continue;
			}
			int distance = station.getWorldLocation().distanceTo(at);
			if (distance < nearestDistance)
			{
				nearestBusyStation = entry[0];
				nearestDistance = distance;
			}
		}
		atBusyStation = nearestDistance <= 2;
	}

	private static boolean isBusy(List<int[]> stationContents, int station)
	{
		for (int[] entry : stationContents)
		{
			if (entry[0] == station)
			{
				return true;
			}
		}
		return false;
	}

	private static final class Step
	{
		MixologyState.LabAction action = MixologyState.LabAction.NONE;
		int station;
		// includes this step's potion
		int stationUses;
		int stationTarget;
		MixPotion mixTarget;
		MixPotion potion;
	}

	// doesn't modify the inputs
	private Step pickStep(java.util.Map<MixPotion, Integer> finishedIn,
		java.util.Map<MixPotion, Integer> unfinishedIn, List<int[]> stationContentsIn, MixPotion vessel)
	{
		java.util.Map<MixPotion, Integer> finished = new java.util.HashMap<>(finishedIn);
		java.util.Map<MixPotion, Integer> unfinished = new java.util.HashMap<>(unfinishedIn);
		List<int[]> stationContents = new ArrayList<>(stationContentsIn);
		Step step = new Step();

		// cover MAKE orders in ranked sequence
		MixPotion stationPotion = null;
		int inProgressStation = 0;
		MixPotion inProgressPotion = null;
		MixPotion vesselCollect = null;
		int makeCount = 0;
		int finishedCovered = 0;
		List<Integer> unfinishedStations = new ArrayList<>();
		for (MixologyState.Order order : state.getOrders())
		{
			if (!order.isMake())
			{
				continue;
			}
			makeCount++;
			MixPotion p = order.getPotion();
			if (take(finished, p))
			{
				finishedCovered++;
				continue;
			}
			unfinishedStations.add(MixologyObjects.stationForModifier(order.getModifier()));
			int stationId = takeStation(stationContents, p);
			if (stationId != 0)
			{
				if (inProgressStation == 0 || stationId == nearestBusyStation)
				{
					inProgressStation = stationId;
					inProgressPotion = p;
				}
				continue;
			}
			if (vessel == p)
			{
				vessel = null;
				vesselCollect = p;
				continue;
			}
			if (take(unfinished, p))
			{
				// THIS order's station, so a second identical potion is
				// guided to the second order's (possibly different) station
				int station = MixologyObjects.stationForModifier(order.getModifier());
				if (step.stationTarget == 0 && !isBusy(stationContentsIn, station))
				{
					step.stationTarget = station;
					stationPotion = p;
				}
				continue;
			}
			if (step.mixTarget == null)
			{
				step.mixTarget = p;
			}
		}

		// single-action queue, in natural gameplay order
		if (atBusyStation && inProgressStation != 0 && inProgressStation == nearestBusyStation)
		{
			step.action = MixologyState.LabAction.ATTEND_STATION;
			step.station = inProgressStation;
			step.potion = inProgressPotion;
		}
		else if (vesselCollect != null)
		{
			step.action = MixologyState.LabAction.COLLECT_VESSEL;
			step.potion = vesselCollect;
		}
		else if (step.mixTarget != null)
		{
			step.action = MixologyState.LabAction.MIX;
			step.potion = step.mixTarget;
		}
		else if (step.stationTarget != 0)
		{
			step.action = MixologyState.LabAction.USE_STATION;
			step.station = step.stationTarget;
			step.potion = stationPotion;
		}
		else if (inProgressStation != 0)
		{
			step.action = MixologyState.LabAction.ATTEND_STATION;
			step.station = inProgressStation;
			step.potion = inProgressPotion;
		}
		else if (makeCount > 0 && finishedCovered == makeCount)
		{
			step.action = MixologyState.LabAction.DEPOSIT;
		}
		for (int station : unfinishedStations)
		{
			if (station == step.station && station != 0)
			{
				step.stationUses++;
			}
		}
		return step;
	}

	// modifies the given tallies
	private Step nextStep(Step step, java.util.Map<MixPotion, Integer> finished,
		java.util.Map<MixPotion, Integer> unfinished, List<int[]> stationContents, MixPotion vessel)
	{
		if (step.potion == null)
		{
			return new Step();
		}
		switch (step.action)
		{
			case MIX:
				vessel = step.potion;
				break;
			case COLLECT_VESSEL:
				vessel = null;
				unfinished.merge(step.potion, 1, Integer::sum);
				break;
			case USE_STATION:
				take(unfinished, step.potion);
				stationContents.add(new int[]{step.station, step.potion.ordinal()});
				break;
			case ATTEND_STATION:
				takeStation(stationContents, step.potion);
				finished.merge(step.potion, 1, Integer::sum);
				break;
			default:
		}
		return pickStep(finished, unfinished, stationContents, vessel);
	}

	@Override
	protected void startUp() throws Exception
	{
		overlayManager.add(overlay);
		overlayManager.add(digweedOverlay);
		overlayManager.add(labOverlay);
		overlayManager.add(screenFlashOverlay);
		hdWorldMarkers.startUp();
		panel = panelProvider.get();
		panel.startAutoRefresh();
		navButton = NavigationButton.builder()
			.tooltip("Noot's Mixology")
			.icon(createIcon())
			.priority(8)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);
		signalsPrimed = false;
	}

	@Override
	protected void shutDown() throws Exception
	{
		overlayManager.remove(overlay);
		overlayManager.remove(digweedOverlay);
		overlayManager.remove(labOverlay);
		overlayManager.remove(screenFlashOverlay);
		hdWorldMarkers.shutDown();
		labObjects.clear();
		if (panel != null)
		{
			panel.stopAutoRefresh();
		}
		if (navButton != null)
		{
			clientToolbar.removeNavigation(navButton);
			navButton = null;
		}
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		state.setTargetReward(config.targetReward());
		state.setInLab(inLab());

		// Reading at tick boundaries sidesteps the mid-delivery window
		// where all order varbits are momentarily reset to zero.
		int[] signals = new int[9];
		for (int i = 0; i < 3; i++)
		{
			signals[i] = client.getVarbitValue(TYPE_VARBITS[i]);
			signals[3 + i] = client.getVarbitValue(MODIFIER_VARBITS[i]);
		}
		signals[6] = client.getVarpValue(VarPlayerID.MIXOLOGY_MOX_POINTS);
		signals[7] = client.getVarpValue(VarPlayerID.MIXOLOGY_AGA_POINTS);
		signals[8] = client.getVarpValue(VarPlayerID.MIXOLOGY_LYE_POINTS);

		if (!signalsPrimed || !java.util.Arrays.equals(signals, lastSignals))
		{
			System.arraycopy(signals, 0, lastSignals, 0, signals.length);
			signalsPrimed = true;
			recompute(signals);
		}
		computeGuidance();
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		if (event.getContainerId() != InventoryID.INV)
		{
			return;
		}
		boolean hadDigweed = inventoryItems.contains(ItemID.MM_LAB_SPECIAL_HERB);
		int vesselValue = client.getVarbitValue(VarbitID.MM_LAB_VESSEL_READY);
		MixPotion vessel = MixPotion.fromVarbit(vesselValue);
		int vesselHeld = vessel == null ? 0 : Collections.frequency(inventoryItems, vessel.getUnfinishedItemId());
		java.util.Map<MixPotion, Integer> wrongHeld = new java.util.HashMap<>();
		for (MixPotion p : wrongFinished.keySet())
		{
			wrongHeld.put(p, Collections.frequency(inventoryItems, p.getFinishedItemId()));
		}
		inventoryItems.clear();
		ItemContainer container = event.getItemContainer();
		if (container != null)
		{
			for (Item item : container.getItems())
			{
				if (item != null && item.getId() > 0)
				{
					inventoryItems.add(item.getId());
				}
			}
		}
		// digweed leaving the inventory inside the lab = combined into a
		// potion (or dropped to unblock spawns); either way keep watching
		// for its target order
		if (hadDigweed && !inventoryItems.contains(ItemID.MM_LAB_SPECIAL_HERB) && inLab())
		{
			digweedArmed = true;
			log.debug("digweed left inventory in the lab, arming target-order watch");
		}
		if (vessel != null && Collections.frequency(inventoryItems, vessel.getUnfinishedItemId()) > vesselHeld)
		{
			collectedVessel = vesselValue;
		}
		// the finished potion can arrive after its station empties
		for (java.util.Map.Entry<MixPotion, Integer> held : wrongHeld.entrySet())
		{
			int now = Collections.frequency(inventoryItems, held.getKey().getFinishedItemId());
			if (now < held.getValue())
			{
				wrongFinished.computeIfPresent(held.getKey(), (p, wrong) -> Math.min(wrong, now));
			}
		}
		wrongFinished.values().removeIf(wrong -> wrong == 0);
		// react instantly (collect -> next lever guidance, no tick lag)
		computeGuidance();
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (MixologyConfig.GROUP.equals(event.getGroup()))
		{
			// reward or mode changes re-rank the same signals
			signalsPrimed = false;
		}
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		// mixer slots, station progress/contents, herbs, skillshots, vessel
		switch (event.getVarbitId())
		{
			case VarbitID.MM_LAB_MIXER_SLOT_0:
			case VarbitID.MM_LAB_MIXER_SLOT_1:
			case VarbitID.MM_LAB_MIXER_SLOT_2:
			case VarbitID.MM_RETORT_PROGRESS:
			case VarbitID.MM_ALEMBIC_PROGRESS:
			case VarbitID.MM_AGITATOR_PROGRESS:
			case VarbitID.MM_HERB_READY_1:
			case VarbitID.MM_HERB_READY_2:
			case VarbitID.MM_HERB_READY_3:
			case VarbitID.MM_HERB_READY_4:
			case VarbitID.MM_LAB_HIT_SKILLSHOT_AGITATOR:
			case VarbitID.MM_LAB_HIT_SKILLSHOT_ALEMBIC:
			case VarbitID.MM_LAB_VESSEL_READY:
			case VarbitID.MM_LAB_AGITATOR_POTION:
			case VarbitID.MM_LAB_RETORT_POTION:
			case VarbitID.MM_LAB_ALEMBIC_POTION:
				computeGuidance();
				break;
			default:
		}
	}

	@Subscribe
	public void onGameObjectSpawned(GameObjectSpawned event)
	{
		labObjects.track(event.getGameObject());
	}

	@Subscribe
	public void onGameObjectDespawned(GameObjectDespawned event)
	{
		labObjects.untrack(event.getGameObject());
	}

	@Subscribe
	public void onDecorativeObjectSpawned(DecorativeObjectSpawned event)
	{
		labObjects.track(event.getDecorativeObject());
	}

	@Subscribe
	public void onDecorativeObjectDespawned(DecorativeObjectDespawned event)
	{
		labObjects.untrack(event.getDecorativeObject());
	}

	@Subscribe
	public void onGroundObjectSpawned(GroundObjectSpawned event)
	{
		labObjects.track(event.getGroundObject());
	}

	@Subscribe
	public void onGroundObjectDespawned(GroundObjectDespawned event)
	{
		labObjects.untrack(event.getGroundObject());
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		switch (event.getGameState())
		{
			case LOADING:
			case LOGIN_SCREEN:
			case HOPPING:
				labObjects.clear();
				state.setQuickActionId(0);
				flashStationId = 0;
				break;
			default:
		}
	}

	/**
	 * Quick-action windows announce themselves with a station VFX; the
	 * window is measured in station progress ticks (agitator 2, alembic 1)
	 * and ends early on a hit (skillshot varbit) or a missed window.
	 */
	@Subscribe
	public void onGraphicsObjectCreated(GraphicsObjectCreated event)
	{
		int id = event.getGraphicsObject().getId();
		if (id == SpotanimID.VFX_MACHINERY_ALCHEMY01_AGITATOR01
			&& client.getVarbitValue(VarbitID.MM_LAB_AGITATOR_POTION) != 0)
		{
			flashStationId = MixologyObjects.STATION_AGITATOR;
			flashStartProgress = client.getVarbitValue(VarbitID.MM_AGITATOR_PROGRESS);
			// the hit varbit may still hold a stale value from a previous
			// success; a hit is a CHANGE from this baseline, not non-zero
			flashStartSkillshot = client.getVarbitValue(VarbitID.MM_LAB_HIT_SKILLSHOT_AGITATOR);
			flashWindow = 2;
		}
		else if (id == SpotanimID.VFX_MACHINERY_ALCHEMY01_ALEMBIC01
			&& client.getVarbitValue(VarbitID.MM_LAB_ALEMBIC_POTION) != 0)
		{
			flashStationId = MixologyObjects.STATION_ALEMBIC;
			flashStartProgress = client.getVarbitValue(VarbitID.MM_ALEMBIC_PROGRESS);
			flashStartSkillshot = client.getVarbitValue(VarbitID.MM_LAB_HIT_SKILLSHOT_ALEMBIC);
			flashWindow = 1;
		}
	}

	/**
	 * Lab guidance: what to mix at the levers, which station to use, and
	 * whether a quick-action window is open. Runs every tick (cheap).
	 */
	private void computeGuidance()
	{
		// vessel
		int vesselPotion = client.getVarbitValue(VarbitID.MM_LAB_VESSEL_READY);
		if (vesselPotion != collectedVessel)
		{
			collectedVessel = 0;
		}
		else if (vesselPotion != 0)
		{
			vesselPotion = 0;
		}
		state.setVesselReady(vesselPotion != 0);

		// tally what exists, by form: finished vs unfinished vs in-station
		// vs in-vessel; orders are then covered IN SEQUENCE so duplicate
		// orders of the same potion each claim their own copy.
		java.util.Map<MixPotion, Integer> finished = new java.util.HashMap<>();
		java.util.Map<MixPotion, Integer> unfinished = new java.util.HashMap<>();
		for (int itemId : inventoryItems)
		{
			boolean known = false;
			for (MixPotion p : MixPotion.values())
			{
				if (itemId == p.getFinishedItemId())
				{
					finished.merge(p, 1, Integer::sum);
					known = true;
				}
				else if (itemId == p.getUnfinishedItemId())
				{
					unfinished.merge(p, 1, Integer::sum);
					known = true;
				}
			}
			// surface unmapped mixology-range items (e.g. digweed-boosted
			// variants) so gaps in the id map show up in the log
			if (!known && itemId >= 29971 && itemId <= 30060 && itemId != 30031
				&& !warnedItemIds.contains(itemId))
			{
				warnedItemIds.add(itemId);
				log.debug("unmapped mixology-range item id {} in inventory", itemId);
			}
		}
		// station contents as (stationObjectId, potion) pairs so covering
		// an order also tells us WHICH station is working for it
		List<int[]> stationContents = new ArrayList<>();
		int[][] stationVarbits = {
			{VarbitID.MM_LAB_AGITATOR_POTION, MixologyObjects.STATION_AGITATOR, VarbitID.MM_AGITATOR_PROGRESS},
			{VarbitID.MM_LAB_RETORT_POTION, MixologyObjects.STATION_RETORT, VarbitID.MM_RETORT_PROGRESS},
			{VarbitID.MM_LAB_ALEMBIC_POTION, MixologyObjects.STATION_ALEMBIC, VarbitID.MM_ALEMBIC_PROGRESS},
		};
		boolean loggedIn = client.getGameState() == GameState.LOGGED_IN;
		java.util.Map<Integer, Integer> stationProgress = new java.util.HashMap<>();
		for (int i = 0; i < stationVarbits.length; i++)
		{
			int value = client.getVarbitValue(stationVarbits[i][0]);
			if (loggedIn)
			{
				trackProcessing(i, stationVarbits[i][1], value);
			}
			MixPotion p = MixPotion.fromVarbit(value);
			if (p != null)
			{
				stationContents.add(new int[]{stationVarbits[i][1], p.ordinal()});
				stationProgress.put(stationVarbits[i][1], client.getVarbitValue(stationVarbits[i][2]));
			}
		}
		state.setStationProgress(stationProgress);
		if (config.remakeWrongPotions())
		{
			for (java.util.Map.Entry<MixPotion, Integer> wrong : wrongFinished.entrySet())
			{
				finished.computeIfPresent(wrong.getKey(), (p, have) -> Math.max(0, have - wrong.getValue()));
			}
		}
		MixPotion vessel = MixPotion.fromVarbit(vesselPotion);

		findNearestBusyStation(stationContents);
		Step step = pickStep(finished, unfinished, stationContents, vessel);
		MixPotion mixTarget = step.mixTarget;
		state.setMixTarget(mixTarget);
		state.setStationTargetId(mixTarget == null ? step.stationTarget : 0);
		state.setLabAction(step.action);
		state.setActionStationId(step.station);
		state.setActionStationUses(step.stationUses);

		Step next = nextStep(step, finished, unfinished, stationContents, vessel);
		state.setNextLabAction(next.action);
		state.setNextActionStationId(next.station);
		state.setNextMixTarget(next.mixTarget);

		// remaining lever pulls = recipe minus current mixer slots
		int[] remaining = new int[3];
		if (mixTarget != null)
		{
			for (char c : mixTarget.getCode().toCharArray())
			{
				remaining[componentIndex(c)]++;
			}
			for (int varbit : new int[]{VarbitID.MM_LAB_MIXER_SLOT_0,
				VarbitID.MM_LAB_MIXER_SLOT_1, VarbitID.MM_LAB_MIXER_SLOT_2})
			{
				int v = client.getVarbitValue(varbit);
				if (v >= 1 && v <= 3 && remaining[v - 1] > 0)
				{
					remaining[v - 1]--;
				}
				else if (v > 3 && !warnedMixerValues)
				{
					warnedMixerValues = true;
					log.debug("unexpected mixer slot value {}, lever counts may ignore current slots", v);
				}
			}
		}
		state.setLeverRemaining(remaining);

		updateDigweed();

		// quick-action flash upkeep
		if (flashStationId != 0)
		{
			boolean agitator = flashStationId == MixologyObjects.STATION_AGITATOR;
			int progress = client.getVarbitValue(agitator
				? VarbitID.MM_AGITATOR_PROGRESS : VarbitID.MM_ALEMBIC_PROGRESS);
			int skillshot = client.getVarbitValue(agitator
				? VarbitID.MM_LAB_HIT_SKILLSHOT_AGITATOR : VarbitID.MM_LAB_HIT_SKILLSHOT_ALEMBIC);
			int potion = client.getVarbitValue(agitator
				? VarbitID.MM_LAB_AGITATOR_POTION : VarbitID.MM_LAB_ALEMBIC_POTION);
			if (skillshot != flashStartSkillshot || potion == 0
				|| progress > flashStartProgress + flashWindow
				|| progress < flashStartProgress)
			{
				flashStationId = 0;
			}
		}
		state.setQuickActionId(flashStationId);
		hdWorldMarkers.update();
	}

	private static int componentIndex(char c)
	{
		return c == 'M' ? 0 : c == 'A' ? 1 : 2;
	}

	/**
	 * Digweed attention: pickable spawns (world highlight + screen flash),
	 * the target order showing up while a digweed is held or already
	 * combined (screen flash), and the combine-now inventory flash.
	 */
	private void updateDigweed()
	{
		// A spot is pickable when its varbit is exactly 1 OR its multiloc
		// impostor is the mature plant (varbit 0 shows the non-pickable
		// young plant, 2 shows nothing; cache-verified). The union
		// tolerates a wrong varbit->corner mapping; log flags disagreement.
		List<Integer> readyHerbs = new ArrayList<>();
		for (int i = 0; i < MixologyObjects.HERB_SPOTS.length; i++)
		{
			int herbId = MixologyObjects.HERB_SPOTS[i];
			if (labObjects.get(herbId) == null)
			{
				continue;
			}
			boolean varbitReady = client.getVarbitValue(HERB_VARBITS[i]) == 1;
			boolean impostorReady = herbImpostorPickable(herbId);
			if (varbitReady || impostorReady)
			{
				readyHerbs.add(herbId);
			}
			if (varbitReady != impostorReady && !warnedHerbSignals)
			{
				warnedHerbSignals = true;
				log.debug("herb spot {} signals disagree: varbit={} impostor={}",
					herbId, varbitReady, impostorReady);
			}
		}
		state.setReadyHerbObjectIds(readyHerbs);
		boolean anyReady = !readyHerbs.isEmpty();
		if (anyReady && !wasHerbReady)
		{
			triggerScreenFlash("Digweed spawned, go pick it!", FLASH_DIGWEED);
		}
		wasHerbReady = anyReady;

		boolean digweedHeld = inventoryItems.contains(ItemID.MM_LAB_SPECIAL_HERB);
		state.setDigweedHeld(digweedHeld);
		MixPotion target = state.getDigweedTarget();
		state.setDigweedComboReady(digweedHeld && target != null
			&& (inventoryItems.contains(target.getUnfinishedItemId())
			|| inventoryItems.contains(target.getFinishedItemId())));

		if (!inLab())
		{
			digweedArmed = false; // digweed withers on leaving the lab
		}
		boolean attention = state.isDigweedTargetOrdered()
			&& (digweedHeld || digweedArmed) && target != null;
		if (attention && !wasTargetAttention)
		{
			triggerScreenFlash(target.getDisplayName() + " ordered, digweed time!", FLASH_ORDERED);
		}
		wasTargetAttention = attention;
	}

	private boolean herbImpostorPickable(int herbId)
	{
		ObjectComposition comp = client.getObjectDefinition(herbId);
		if (comp == null || comp.getImpostorIds() == null)
		{
			return false;
		}
		ObjectComposition impostor = comp.getImpostor();
		return impostor != null && impostor.getId() == MixologyObjects.HERB_MATURE;
	}

	private void triggerScreenFlash(String text, Color color)
	{
		if (!config.flashScreenDigweed() || !state.isInLab())
		{
			return;
		}
		state.setScreenFlashText(text);
		state.setScreenFlashColor(color);
		state.setScreenFlashUntilMs(System.currentTimeMillis() + 3200);
	}

	private boolean inLab()
	{
		Player local = client.getLocalPlayer();
		if (local == null)
		{
			return false;
		}
		WorldPoint location = local.getWorldLocation();
		return location.getPlane() == 0 && location.getRegionID() == LAB_REGION;
	}

	private void recompute(int[] signals)
	{
		// points changing while the digweed target was ordered = that
		// deposit presumably included the boosted potion, so stop watching
		boolean pointsChanged = state.getMox() != signals[6]
			|| state.getAga() != signals[7] || state.getLye() != signals[8];
		if (pointsChanged && state.isDigweedTargetOrdered())
		{
			digweedArmed = false;
		}

		state.setMox(signals[6]);
		state.setAga(signals[7]);
		state.setLye(signals[8]);

		if (state.getSessionStartBundles() < 0 && (signals[6] + signals[7] + signals[8]) > 0)
		{
			state.setSessionStartBundles(state.bundles());
			state.setSessionStartMs(System.currentTimeMillis());
		}
		if (signals[6] + signals[7] + signals[8] > 0)
		{
			state.recordBalanceSample();
		}

		// collect the current orders
		List<MixPotion> potions = new ArrayList<>();
		List<Integer> modifiers = new ArrayList<>();
		for (int i = 0; i < 3; i++)
		{
			MixPotion potion = MixPotion.fromVarbit(signals[i]);
			if (potion != null)
			{
				potions.add(potion);
				modifiers.add(signals[3 + i]);
			}
		}

		// Best deposit SET: fulfilling 2 orders in one deposit gives +20%
		// resin, all 3 gives +40%, so evaluate every subset with its
		// bonus, not potions individually.
		int n = potions.size();
		int bestMask = 0;
		double bestMetric = -1;
		double bestGain = 0;
		boolean perPotion = config.optimizeMode() == MixologyConfig.OptimizeMode.PER_POTION;
		for (int mask = 1; mask < (1 << n); mask++)
		{
			int count = Integer.bitCount(mask);
			double bonus = count == 3 ? 1.4 : count == 2 ? 1.2 : 1.0;
			int dm = 0;
			int da = 0;
			int dl = 0;
			for (int i = 0; i < n; i++)
			{
				if ((mask & (1 << i)) != 0)
				{
					dm += potions.get(i).getMoxPoints();
					da += potions.get(i).getAgaPoints();
					dl += potions.get(i).getLyePoints();
				}
			}
			double gain = state.bundlesFor(
				state.getMox() + (int) (dm * bonus),
				state.getAga() + (int) (da * bonus),
				state.getLye() + (int) (dl * bonus)) - state.bundles();
			// Time mode divides by potion count: boards reroll on any
			// deposit, so gain per potion of effort is what compounds.
			double metric = perPotion ? gain / count : gain;
			if (metric > bestMetric + 1e-12
				|| (Math.abs(metric - bestMetric) <= 1e-12 && bestMask != 0
				&& count < Integer.bitCount(bestMask)))
			{
				bestMetric = metric;
				bestGain = gain;
				bestMask = mask;
			}
		}

		List<MixologyState.Order> scored = new ArrayList<>();
		for (int i = 0; i < n; i++)
		{
			scored.add(new MixologyState.Order(potions.get(i), modifiers.get(i),
				state.marginalGain(potions.get(i), 1), 0,
				(bestMask & (1 << i)) != 0));
		}
		scored.sort(Comparator
			.comparing(MixologyState.Order::isMake).reversed()
			.thenComparing(Comparator.comparingDouble(MixologyState.Order::getScore).reversed()));
		List<MixologyState.Order> ranked = new ArrayList<>();
		for (int i = 0; i < scored.size(); i++)
		{
			MixologyState.Order o = scored.get(i);
			ranked.add(new MixologyState.Order(o.getPotion(), o.getModifier(), o.getScore(), i, o.isMake()));
		}
		state.setOrders(ranked);
		state.setBestSetSize(Integer.bitCount(bestMask));
		state.setBestSetGain(Math.max(0, bestGain));
		state.setBestSetBonusPct(Integer.bitCount(bestMask) == 3 ? 40
			: Integer.bitCount(bestMask) == 2 ? 20 : 0);
		state.setRerollAdvised(bestGain <= 1e-12 && !ranked.isEmpty());

		if (!ranked.isEmpty())
		{
			log.debug("mixology points: mox={} aga={} lye={} bundles={}",
				state.getMox(), state.getAga(), state.getLye(),
				String.format("%.3f", state.bundles()));
			for (MixologyState.Order o : ranked)
			{
				log.debug("mixology order rank {}: {} ({}) score={} [raw type varbits {},{},{}]",
					o.getRank(), o.getPotion().getDisplayName(),
					MixPotion.modifierName(o.getModifier()),
					String.format("%.4f", o.getScore()),
					signals[0], signals[1], signals[2]);
			}
		}

		// digweed: the potion whose DOUBLED reward adds the most on top of
		// its base reward (ties -> highest total, which favours Mixalot)
		MixPotion bestTarget = null;
		double bestValue = -1;
		for (MixPotion p : MixPotion.values())
		{
			double bonus = state.bundlesFor(
				state.getMox() + 2 * p.getMoxPoints(),
				state.getAga() + 2 * p.getAgaPoints(),
				state.getLye() + 2 * p.getLyePoints())
				- state.bundlesFor(
				state.getMox() + p.getMoxPoints(),
				state.getAga() + p.getAgaPoints(),
				state.getLye() + p.getLyePoints());
			int total = p.getMoxPoints() + p.getAgaPoints() + p.getLyePoints();
			if (bonus > bestValue + 1e-12
				|| (Math.abs(bonus - bestValue) <= 1e-12 && bestTarget != null
				&& total > bestTarget.getMoxPoints() + bestTarget.getAgaPoints() + bestTarget.getLyePoints()))
			{
				bestValue = bonus;
				bestTarget = p;
			}
		}
		state.setDigweedTarget(bestTarget);
		if (bestTarget != null && !ranked.isEmpty())
		{
			log.debug("mixology digweed target: {}", bestTarget.getDisplayName());
		}
		boolean ordered = false;
		for (MixologyState.Order o : ranked)
		{
			if (o.getPotion() == bestTarget)
			{
				ordered = true;
				break;
			}
		}
		state.setDigweedTargetOrdered(ordered);
	}

	private static BufferedImage createIcon()
	{
		BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = icon.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
		g.setColor(new Color(30, 70, 35));
		g.fillRoundRect(0, 0, 16, 16, 5, 5);
		g.setColor(new Color(120, 230, 120));
		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 8));
		g.drawString("MIX", 1, 11);
		g.dispose();
		return icon;
	}

	@Provides
	MixologyConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(MixologyConfig.class);
	}
}
