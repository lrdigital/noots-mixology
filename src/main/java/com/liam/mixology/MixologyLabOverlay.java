package com.liam.mixology;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.outline.ModelOutlineRenderer;

@Singleton
public class MixologyLabOverlay extends Overlay
{
	private final Client client;
	private final MixologyConfig config;
	private final LabHighlights highlights;
	private final HdWorldMarkers hdWorldMarkers;
	private final ModelOutlineRenderer outliner;

	@Inject
	private MixologyLabOverlay(Client client, MixologyConfig config, LabHighlights highlights,
		HdWorldMarkers hdWorldMarkers, ModelOutlineRenderer outliner)
	{
		this.client = client;
		this.config = config;
		this.highlights = highlights;
		this.hdWorldMarkers = hdWorldMarkers;
		this.outliner = outliner;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_SCENE);
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		if (hdWorldMarkers.isActive())
		{
			return null;
		}
		for (LabHighlights.Highlight highlight : highlights.get())
		{
			if (!highlight.isLabelOnly())
			{
				outliner.drawOutline(highlight.getObject(), highlight.getWidth(), highlight.getColor(), 2);
			}
			if (highlight.getLabel() != null)
			{
				drawLabel(graphics, highlight);
			}
		}
		return null;
	}

	private void drawLabel(Graphics2D graphics, LabHighlights.Highlight highlight)
	{
		String text = highlight.getLabel();
		Point location = Perspective.getCanvasTextLocation(
			client, graphics, highlight.getObject().getLocalLocation(), text, 120);
		if (location == null)
		{
			return;
		}
		float size = 16f * config.overlayScale() / 100f;
		graphics.setFont(graphics.getFont().deriveFont(Font.BOLD, size));
		graphics.setColor(Color.BLACK);
		graphics.drawString(text, location.getX() + 1, location.getY() + 1);
		graphics.setColor(highlight.getColor());
		graphics.drawString(text, location.getX(), location.getY());
	}
}
