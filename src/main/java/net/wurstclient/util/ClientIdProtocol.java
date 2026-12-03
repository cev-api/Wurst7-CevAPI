/*
 * Copyright (c) 2014-2026 Wurst-Imperium and contributors.
 *
 * This source code is subject to the terms of the GNU General Public
 * License, version 3. If a copy of the GPL was not distributed with this
 * file, You can obtain one at: https://www.gnu.org/licenses/gpl-3.0.txt
 */
package net.wurstclient.util;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Independent ClientID 1.1.x wire format shared by Fabric and Spigot. */
public final class ClientIdProtocol
{
	public static final String VERSION = "1.1.4";
	public static final List<String> FIXTURE =
		List.of("minecraft", "java", "fabricloader", "fabric-api", "clientid");
	public static final List<String> MESSAGES =
		List.of("modcheck", "modlist", "packlist", "clientversion");
	public static final CustomPacketPayload.Type<Charts> CHARTS =
		new CustomPacketPayload.Type<>(id("charts"));
	public static final StreamCodec<FriendlyByteBuf, Charts> CHARTS_CODEC =
		StreamCodec.of((buf, value) -> buf.writeBoolean(value.disabled()),
			buf -> new Charts(buf.readBoolean()));
	
	private ClientIdProtocol()
	{}
	
	public static Identifier id(String path)
	{
		return Identifier.fromNamespaceAndPath("clientid", path);
	}
	
	public static CustomPacketPayload.Type<Text> type(String path)
	{
		return new CustomPacketPayload.Type<>(id(path));
	}
	
	public static StreamCodec<FriendlyByteBuf, Text> codec(String path)
	{
		return StreamCodec.of((buf, value) -> buf.writeUtf(value.value()),
			buf -> new Text(type(path), buf.readUtf()));
	}
	
	public static boolean isChannel(Identifier id)
	{
		return id.getNamespace().equals("clientid")
			&& (MESSAGES.contains(id.getPath()) || id.equals(CHARTS.id()));
	}
	
	public static void validateInventory(List<String> mods)
	{
		if(mods.size() < 5 || !mods.contains("clientid")
			|| new HashSet<>(mods).size() != mods.size()
			|| mods.stream().anyMatch(mod -> !mod.matches("[a-z][a-z0-9_-]*"))
			|| String.join(",", mods).length() > 32767)
			throw new IllegalArgumentException(
				"Invalid ClientID test inventory");
	}
	
	public static List<Text> handshake(UUID player, List<String> mods)
	{
		validateInventory(mods);
		return List.of(new Text(type("modcheck"), player.toString()),
			new Text(type("modlist"), String.join(",", mods)),
			new Text(type("packlist"), "vanilla"),
			new Text(type("clientversion"), VERSION));
	}
	
	public record Text(CustomPacketPayload.Type<Text> type, String value)
		implements CustomPacketPayload
	{}
	
	public record Charts(boolean disabled) implements CustomPacketPayload
	{
		@Override
		public Type<Charts> type()
		{
			return CHARTS;
		}
	}
	
	/** Synchronized because JOIN/receivers and transport callbacks differ. */
	public static final class Session
	{
		private boolean started;
		private boolean closed;
		private boolean failed;
		private Boolean charts;
		
		public Session()
		{}
		
		public synchronized boolean start()
		{
			if(started || closed || failed)
				return false;
			started = true;
			return true;
		}
		
		public synchronized boolean receiveCharts(boolean disabled)
		{
			if(!started || closed || failed)
				return false;
			charts = disabled;
			return true;
		}
		
		public synchronized Boolean charts()
		{
			return charts;
		}
		
		public synchronized void fail()
		{
			failed = true;
		}
		
		public synchronized boolean active()
		{
			return !closed && !failed;
		}
		
		public synchronized void close()
		{
			closed = true;
			charts = null;
		}
	}
}
