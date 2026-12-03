/*
 * Copyright (c) 2014-2026 Wurst-Imperium and contributors.
 *
 * This source code is subject to the terms of the GNU General Public
 * License, version 3. If a copy of the GPL was not distributed with this
 * file, You can obtain one at: https://www.gnu.org/licenses/gpl-3.0.txt
 */
package net.wurstclient.util;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.handshake.ClientIntent;
import net.minecraft.resources.Identifier;

/** Connection-scoped adapter. Only this protocol's PLAY codecs are global. */
public final class ClientIdEmulation
{
	private static final Map<Connection, ClientIdProtocol.Session> SESSIONS =
		Collections.synchronizedMap(new WeakHashMap<>());
	private final BooleanSupplier enabled;
	private final Consumer<String> log;
	private final boolean available;
	
	public ClientIdEmulation(BooleanSupplier enabled, Consumer<String> log)
	{
		this.enabled = enabled;
		this.log = log;
		// Loader metadata is only read. Never touch another mod's codecs.
		available = registerProtocol(
			FabricLoader.getInstance().isModLoaded("clientid"));
		if(!available)
			return;
		ClientPlayConnectionEvents.INIT.register((handler, client) -> {
			Connection connection = handler.getConnection();
			if(!active(connection))
				return;
			ClientIdProtocol.Session session = SESSIONS.get(connection);
			boolean registered = ClientPlayNetworking.registerReceiver(
				ClientIdProtocol.CHARTS, (payload, context) -> {
					if(!active(connection)
						|| SESSIONS.get(connection) != session
						|| !session.receiveCharts(payload.disabled()))
						log.accept("UNEXPECTED CHARTS");
					else
						log.accept("CHARTS RECEIVED");
				});
			if(!registered)
			{
				session.fail();
				log.accept("RECEIVER CONFLICT");
			}else
				log.accept("PLAY PROTOCOL REGISTERED (1.1.x)");
		});
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
			Connection connection = handler.getConnection();
			if(!active(connection) || !connection.isConnected())
				return;
			ClientIdProtocol.Session session = SESSIONS.get(connection);
			if(!session.start())
			{
				log.accept("DUPLICATE HANDSHAKE SUPPRESSED");
				return;
			}
			log.accept("HANDSHAKE STARTED (1.1.4; minimum supported 1.1.1)");
			try
			{
				for(var payload : ClientIdProtocol.handshake(
					client.getGameProfile().id(), ClientIdProtocol.FIXTURE))
					connection.send(new ServerboundCustomPayloadPacket(payload),
						future -> {
							if(!future.isSuccess())
							{
								session.fail();
								log.accept("HANDSHAKE WRITE FAILED");
							}
						});
				log.accept("HANDSHAKE QUEUED");
			}catch(RuntimeException e)
			{
				session.fail();
				log.accept("HANDSHAKE FAILED");
			}
		});
		ClientPlayConnectionEvents.DISCONNECT
			.register((handler, client) -> disconnect(handler.getConnection()));
	}
	
	/**
	 * Check every slot before writing any registration, including partial
	 * conflicts.
	 */
	static synchronized boolean registerProtocol(boolean companionInstalled)
	{
		if(companionInstalled
			|| ClientIdProtocol.MESSAGES.stream()
				.anyMatch(path -> PayloadTypeRegistryImpl.SERVERBOUND_PLAY
					.get(ClientIdProtocol.id(path)) != null)
			|| PayloadTypeRegistryImpl.CLIENTBOUND_PLAY
				.get(ClientIdProtocol.CHARTS.id()) != null)
			return false;
		for(String path : ClientIdProtocol.MESSAGES)
			PayloadTypeRegistry.serverboundPlay().register(
				ClientIdProtocol.type(path), ClientIdProtocol.codec(path));
		PayloadTypeRegistry.clientboundPlay().register(ClientIdProtocol.CHARTS,
			ClientIdProtocol.CHARTS_CODEC);
		return true;
	}
	
	public void observe(Connection connection, Packet<?> packet)
	{
		if(!(packet instanceof ClientIntentionPacket intention))
			return;
		disconnect(connection);
		if(!enabled.getAsBoolean()
			|| intention.intention() == ClientIntent.STATUS)
			return;
		if(!available)
		{
			log.accept(
				"EMULATOR DEFERRED (companion installed or codec conflict)");
			return;
		}
		SESSIONS.put(connection, new ClientIdProtocol.Session());
		log.accept("CONNECTION REGISTERED");
	}
	
	public void observeIncoming(Connection connection, Packet<?> packet)
	{
		if(!active(connection))
			return;
		if(packet instanceof ClientboundCustomPayloadPacket custom
			&& custom.payload().type().id().getNamespace().equals("clientid")
			&& !(custom.payload() instanceof ClientIdProtocol.Charts))
			log.accept("UNEXPECTED PAYLOAD OR INCOMPATIBLE PROTOCOL");
		if(packet instanceof ClientboundDisconnectPacket disconnect)
		{
			String reason = disconnect.reason().getString()
				.toLowerCase(java.util.Locale.ROOT);
			if(reason.contains("clientid") && (reason.contains("version")
				|| reason.contains("unsupported")))
				log.accept(
					"SERVER REJECTED CLIENTID (possible incompatible version or incomplete handshake)");
		}
	}
	
	public boolean active(Connection connection)
	{
		ClientIdProtocol.Session session = SESSIONS.get(connection);
		return available && enabled.getAsBoolean() && session != null
			&& session.active();
	}
	
	public Boolean allowPayload(Connection connection, Identifier channel)
	{
		Boolean decision = allow(connection, channel);
		if(!Boolean.TRUE.equals(decision))
			return decision;
		return connection.getPacketListener() != null
			&& connection.getPacketListener()
				.protocol() == net.minecraft.network.ConnectionProtocol.PLAY;
	}
	
	/** Tri-state override applies only to our codecs, never the real mod. */
	public Boolean allow(Connection connection, Identifier channel)
	{
		if(!available || !ClientIdProtocol.isChannel(channel))
			return null;
		return active(connection);
	}
	
	public void disconnect(Connection connection)
	{
		ClientIdProtocol.Session session = SESSIONS.get(connection);
		if(session != null)
			log.accept(
				"CONNECTION CLOSED (server may reject unsupported versions or fixtures)");
		clear(connection);
	}
	
	public static void clear(Connection connection)
	{
		ClientIdProtocol.Session session = SESSIONS.remove(connection);
		if(session != null)
			session.close();
	}
}
