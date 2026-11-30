package com.liam.mixology;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Value;
import net.runelite.api.TileObject;

/**
 * In-world lab guidance: lever outlines with remaining pull counts for
 * the next mix, the target station, the quick-action flash, and the
 * ready vessel.
 */
@Singleton
public class LabHighlights
{
	private static final Color MOX = new Color(90, 130, 255);
	private static final Color AGA = new Color(60, 200, 80);
	private static final Color LYE = new Color(235, 70, 70);
	private static final Color STATION = new Color(255, 0, 255);
	private static final Color QUICK = new Color(0, 255, 60);
	private static final Color VESSEL = new Color(255, 255, 255);
	private static final Color DIGWEED = new Color(255, 220, 60);
	private static final Color NEXT = new Color(150, 150, 150);

	@Value
	public static class Highlight
	{
		TileObject object;
		Color color;
		int width;
		String label;

		static Highlight label(TileObject object, Color color, String text)
		{
			return new Highlight(object, color, 0, text);
		}

		boolean isLabelOnly()
		{
			return width == 0;
		}
	}

	private final MixologyState state;
	private final MixologyConfig config;
	private final MixologyObjects objects;

	@Inject
	private LabHighlights(MixologyState state, MixologyConfig config, MixologyObjects objects)
	{
		this.state = state;
		this.config = config;
		this.objects = objects;
	}

	public List<Highlight> get()
	{
		List<Highlight> highlights = new ArrayList<>();
		if (!state.isInLab())
		{
			return highlights;
		}

		// pickable digweed despawns in ~20s, so it draws alongside
		// whatever else is on screen, never queued behind it
		if (config.highlightDigweedSpawn())
		{
			for (int herbId : state.getReadyHerbObjectIds())
			{
				add(highlights, herbId, DIGWEED, 4, "Digweed!");
			}
		}

		// the quick-action window is a two-tick reflex cue: while open it
		// IS the action, overriding whatever the queue was showing
		if (config.guideQuickAction() && state.getQuickActionId() != 0
			&& add(highlights, state.getQuickActionId(), QUICK, 5, "CLICK!"))
		{
			return highlights;
		}

		// otherwise exactly ONE action on screen, in gameplay order
		switch (state.getLabAction())
		{
			case COLLECT_VESSEL:
				add(highlights, MixologyObjects.VESSEL, VESSEL, 3, "Collect");
				break;
			case MIX:
				if (config.guideLevers())
				{
					int[] remaining = state.getLeverRemaining();
					addLever(highlights, MixologyObjects.LEVER_MOX, remaining[0], MOX);
					addLever(highlights, MixologyObjects.LEVER_AGA, remaining[1], AGA);
					addLever(highlights, MixologyObjects.LEVER_LYE, remaining[2], LYE);
				}
				break;
			case USE_STATION:
				if (config.guideStations())
				{
					int uses = state.getActionStationUses();
					add(highlights, state.getActionStationId(), STATION, 3, "Insert" + (uses > 1 ? " ×" + uses : ""));
				}
				break;
			case ATTEND_STATION:
				if (config.guideStations())
				{
					int uses = state.getActionStationUses();
					add(highlights, state.getActionStationId(), STATION, 2, uses > 1 ? "×" + uses : null);
				}
				break;
			case DEPOSIT:
				add(highlights, MixologyObjects.CONVEYOR, QUICK, 3, "Deposit");
				break;
			default:
		}

		if (config.previewNextStep())
		{
			addNextStep(highlights);
		}
		if (config.guideStations() && config.showStationTicks())
		{
			addTicks(highlights);
		}
		return highlights;
	}

	// assumes no speed-up clicks
	private void addTicks(List<Highlight> highlights)
	{
		for (java.util.Map.Entry<Integer, Integer> busy : state.getStationProgress().entrySet())
		{
			TileObject object = objects.get(busy.getKey());
			if (object == null)
			{
				continue;
			}
			int ticks = Math.max(1, 19 - busy.getValue());
			String text = String.valueOf(ticks);
			int index = indexOf(highlights, object);
			if (index < 0)
			{
				highlights.add(Highlight.label(object, NEXT, text));
				continue;
			}
			Highlight highlight = highlights.get(index);
			String label = highlight.getLabel() == null ? text : text + " (" + highlight.getLabel() + ")";
			highlights.set(index, new Highlight(object, highlight.getColor(), highlight.getWidth(), label));
		}
	}

	private static int indexOf(List<Highlight> highlights, TileObject object)
	{
		for (int i = 0; i < highlights.size(); i++)
		{
			if (highlights.get(i).getObject() == object)
			{
				return i;
			}
		}
		return -1;
	}

	private void addNextStep(List<Highlight> highlights)
	{
		switch (state.getNextLabAction())
		{
			case COLLECT_VESSEL:
				addNext(highlights, MixologyObjects.VESSEL);
				break;
			case MIX:
				MixPotion potion = state.getNextMixTarget();
				if (config.guideLevers() && potion != null)
				{
					String code = potion.getCode();
					if (code.indexOf('M') >= 0)
					{
						addNext(highlights, MixologyObjects.LEVER_MOX);
					}
					if (code.indexOf('A') >= 0)
					{
						addNext(highlights, MixologyObjects.LEVER_AGA);
					}
					if (code.indexOf('L') >= 0)
					{
						addNext(highlights, MixologyObjects.LEVER_LYE);
					}
				}
				break;
			case USE_STATION:
			case ATTEND_STATION:
				if (config.guideStations())
				{
					addNext(highlights, state.getNextActionStationId());
				}
				break;
			case DEPOSIT:
				addNext(highlights, MixologyObjects.CONVEYOR);
				break;
			default:
		}
	}

	private void addNext(List<Highlight> highlights, int objectId)
	{
		TileObject object = objects.get(objectId);
		if (object != null && indexOf(highlights, object) < 0)
		{
			highlights.add(new Highlight(object, NEXT, 2, null));
		}
	}

	private void addLever(List<Highlight> highlights, int objectId, int remaining, Color color)
	{
		if (remaining > 0)
		{
			add(highlights, objectId, color, 3, "×" + remaining);
		}
	}

	private boolean add(List<Highlight> highlights, int objectId, Color color, int width, String label)
	{
		TileObject object = objects.get(objectId);
		if (object == null)
		{
			return false;
		}
		highlights.add(new Highlight(object, color, width, label));
		return true;
	}
}
