package com.liam.mixology;

import java.util.ArrayList;
import java.util.List;
import javax.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import lombok.Value;

/**
 * Current mixology situation + the bundle math. A "bundle" is one unit of
 * the selected target reward (e.g. aldarium at 80 mox / 60 aga / 90 lye);
 * effective wealth is the minimum of the per-resin ratios, so scoring a
 * potion = how much it raises that minimum. Mutated on the client thread;
 * panel reads snapshots.
 */
@Singleton
@Getter
@Setter
public class MixologyState
{
	private MixologyReward targetReward = MixologyReward.ALDARIUM;

	@Value
	public static class Order
	{
		MixPotion potion;
		int modifier;
		double score;
		int rank;
		/**
		 * True if this order is part of the best deposit set.
		 */
		boolean make;
	}

	private int mox;
	private int aga;
	private int lye;

	private List<Order> orders = new ArrayList<>();
	private MixPotion digweedTarget;
	private boolean digweedTargetOrdered;

	/**
	 * The best deposit set: how many potions, its total bundle gain, and
	 * the multi-order bonus percent it earns (0/20/40).
	 */
	private int bestSetSize;
	private double bestSetGain;
	private int bestSetBonusPct;

	/**
	 * True when nothing on this board helps the binding resin: the MAKE
	 * mark is only there to reroll the board.
	 */
	private boolean rerollAdvised;

	/**
	 * The local player is inside the lab region; set each tick.
	 */
	private boolean inLab;

	// ---- lab guidance (computed each tick on the client thread) ----

	/**
	 * The single current action, in natural gameplay order.
	 */
	public enum LabAction
	{
		NONE, COLLECT_VESSEL, MIX, USE_STATION, ATTEND_STATION, DEPOSIT
	}

	private LabAction labAction = LabAction.NONE;

	/**
	 * The station object id for USE_STATION / ATTEND_STATION actions.
	 */
	private int actionStationId;

	// includes the current order
	private int actionStationUses;

	// by station object id, done at about 19
	private java.util.Map<Integer, Integer> stationProgress = new java.util.HashMap<>();

	private LabAction nextLabAction = LabAction.NONE;

	private int nextActionStationId;

	private MixPotion nextMixTarget;

	/**
	 * The next potion to mix at the levers, or null when nothing to mix.
	 */
	private MixPotion mixTarget;

	/**
	 * Remaining lever pulls for the mix target: [mox, aga, lye].
	 */
	private int[] leverRemaining = new int[3];

	/**
	 * Station object id to use next (0 = none).
	 */
	private int stationTargetId;

	/**
	 * Station object id currently flashing its quick-action window
	 * (0 = none).
	 */
	private int quickActionId;

	/**
	 * The mixing vessel holds a finished mix ready to collect.
	 */
	private boolean vesselReady;

	// ---- digweed attention (client thread only) ----

	/**
	 * Herb spot object ids with a pickable digweed right now.
	 */
	private List<Integer> readyHerbObjectIds = new ArrayList<>();

	/**
	 * A digweed is in the inventory.
	 */
	private boolean digweedHeld;

	/**
	 * Digweed AND its target potion are both in the inventory, ready to
	 * combine right now.
	 */
	private boolean digweedComboReady;

	/**
	 * Full-screen attention flash: active while now < untilMs.
	 */
	private long screenFlashUntilMs;
	private String screenFlashText = "";
	private java.awt.Color screenFlashColor = java.awt.Color.YELLOW;

	// session rate tracking for the ETA
	private double sessionStartBundles = -1;
	private long sessionStartMs;

	/**
	 * Session samples of (epochMs, balancePercent) for the ratio graph.
	 * Written on the client thread, read from the EDT.
	 */
	private final List<double[]> balanceSamples = new ArrayList<>();
	private int lastSampledMox = -1;
	private int lastSampledAga = -1;
	private int lastSampledLye = -1;

	/**
	 * Switching rewards rescales every ratio, so session rate tracking and
	 * the balance graph restart from the new baseline.
	 */
	public void setTargetReward(MixologyReward reward)
	{
		if (reward == null || reward == targetReward)
		{
			return;
		}
		targetReward = reward;
		sessionStartBundles = -1;
		sessionStartMs = 0;
		synchronized (this)
		{
			balanceSamples.clear();
			lastSampledMox = -1;
			lastSampledAga = -1;
			lastSampledLye = -1;
		}
	}

	/**
	 * Ratio balance: min/max of the cost-normalized resin ratios. 100% =
	 * points exactly proportional to the target reward's cost.
	 */
	public double balancePercent()
	{
		double rm = mox / (double) targetReward.getMoxCost();
		double ra = aga / (double) targetReward.getAgaCost();
		double rl = lye / (double) targetReward.getLyeCost();
		double max = Math.max(rm, Math.max(ra, rl));
		if (max <= 0)
		{
			return 0;
		}
		return 100.0 * Math.min(rm, Math.min(ra, rl)) / max;
	}

	public synchronized void recordBalanceSample()
	{
		if (mox == lastSampledMox && aga == lastSampledAga && lye == lastSampledLye)
		{
			return;
		}
		lastSampledMox = mox;
		lastSampledAga = aga;
		lastSampledLye = lye;
		balanceSamples.add(new double[]{System.currentTimeMillis(), balancePercent()});
		if (balanceSamples.size() > 2000)
		{
			balanceSamples.remove(0);
		}
	}

	public synchronized List<double[]> balanceSamplesCopy()
	{
		return new ArrayList<>(balanceSamples);
	}

	public double bundles()
	{
		return bundlesFor(mox, aga, lye);
	}

	public double bundlesFor(int mox, int aga, int lye)
	{
		return Math.min(mox / (double) targetReward.getMoxCost(),
			Math.min(aga / (double) targetReward.getAgaCost(),
				lye / (double) targetReward.getLyeCost()));
	}

	public int buyableNow()
	{
		return (int) Math.floor(bundles());
	}

	/**
	 * Marginal bundle gain from receiving this potion's points
	 * ({@code times} = 1 normally, 2 for digweed-boosted).
	 */
	public double marginalGain(MixPotion p, int times)
	{
		return bundlesFor(mox + times * p.getMoxPoints(),
			aga + times * p.getAgaPoints(),
			lye + times * p.getLyePoints()) - bundles();
	}
}
