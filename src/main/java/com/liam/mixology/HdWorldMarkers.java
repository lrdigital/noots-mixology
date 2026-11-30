package com.liam.mixology;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.PluginChanged;
import net.runelite.client.events.PluginMessage;
import net.runelite.client.events.ProfileChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginManager;

@Singleton
public class HdWorldMarkers
{
	private final PluginManager pluginManager;
	private final EventBus eventBus;
	private final ClientThread clientThread;
	private final LabHighlights highlights;

	private volatile boolean active;
	private volatile List<LabHighlights.Highlight> shown = Collections.emptyList();

	@Inject
	private HdWorldMarkers(PluginManager pluginManager, EventBus eventBus, ClientThread clientThread,
		LabHighlights highlights)
	{
		this.pluginManager = pluginManager;
		this.eventBus = eventBus;
		this.clientThread = clientThread;
		this.highlights = highlights;
	}

	public boolean isActive()
	{
		return active;
	}

	void startUp()
	{
		for (Plugin plugin : pluginManager.getPlugins())
		{
			if (isHdWorldMarkers(plugin))
			{
				active = pluginManager.isPluginActive(plugin);
			}
		}
		eventBus.register(this);
	}

	void shutDown()
	{
		eventBus.unregister(this);
		clientThread.invoke(() -> send(Collections.emptyList()));
	}

	void update()
	{
		if (!active)
		{
			return;
		}
		List<LabHighlights.Highlight> now = highlights.get();
		if (!now.equals(shown))
		{
			send(now);
		}
	}

	// resend markers on logout, hop, profile change, hd world markers disable

	@Subscribe
	public void onPluginChanged(PluginChanged event)
	{
		if (isHdWorldMarkers(event.getPlugin()))
		{
			active = event.isLoaded();
			shown = Collections.emptyList();
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		switch (event.getGameState())
		{
			case LOGIN_SCREEN:
			case HOPPING:
			case CONNECTION_LOST:
				shown = Collections.emptyList();
				break;
			default:
		}
	}

	@Subscribe
	public void onProfileChanged(ProfileChanged event)
	{
		shown = Collections.emptyList();
	}

	private void send(List<LabHighlights.Highlight> now)
	{
		List<Map<String, Object>> outlines = new ArrayList<>();
		List<Map<String, Object>> labels = new ArrayList<>();
		for (LabHighlights.Highlight highlight : now)
		{
			if (!highlight.isLabelOnly())
			{
				Map<String, Object> outline = new HashMap<>();
				outline.put("object", highlight.getObject());
				outline.put("style", "outline");
				outline.put("color", highlight.getColor());
				outline.put("fill", new Color(0, 0, 0, 0));
				outline.put("width", 2);
				outlines.add(outline);
			}

			if (highlight.getLabel() != null)
			{
				Map<String, Object> label = new HashMap<>();
				label.put("text", highlight.getLabel());
				label.put("color", highlight.getColor());
				label.put("point", highlight.getObject().getWorldLocation());
				label.put("height", 120);
				labels.add(label);
			}
		}
		post("objects", outlines);
		post("texts", labels);
		shown = now;
	}

	private void post(String name, List<Map<String, Object>> entries)
	{
		Map<String, Object> data = new HashMap<>();
		data.put("owner", "noots-mixology");
		data.put(name, entries);
		eventBus.post(new PluginMessage("hd-world-markers", name, data));
	}

	private static boolean isHdWorldMarkers(Plugin plugin)
	{
		return plugin.getClass().getName().equals("com.hdworldmarkers.HdWorldMarkersPlugin");
	}
}
