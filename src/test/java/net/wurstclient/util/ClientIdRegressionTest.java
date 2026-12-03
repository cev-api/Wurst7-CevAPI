/*
 * Copyright (c) 2014-2026 Wurst-Imperium and contributors.
 *
 * This source code is subject to the terms of the GNU General Public
 * License, version 3. If a copy of the GPL was not distributed with this
 * file, You can obtain one at: https://www.gnu.org/licenses/gpl-3.0.txt
 */
package net.wurstclient.util;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;

/**
 * CPU checks; the server acceptance predicates below track both pinned
 * branches.
 */
public final class ClientIdRegressionTest
{
	private static int checks;
	
	public static void main(String[] args) throws Exception
	{
		channels();
		wireCompatibility();
		inventories();
		lifecycle();
		transport();
		policies();
		registrations();
		System.out.println("ClientID regression checks passed: " + checks);
	}
	
	private static void channels()
	{
		check(!ClientIdProtocol.isChannel(ClientIdProtocol.id("unrelated")));
		for(String path : ClientIdProtocol.MESSAGES)
			check(ClientIdProtocol.isChannel(ClientIdProtocol.id(path)));
		check(ClientIdProtocol.isChannel(ClientIdProtocol.CHARTS.id()));
		check(!ClientIdProtocol.isChannel(net.minecraft.resources.Identifier
			.fromNamespaceAndPath("other", "modcheck")));
	}
	
	private static void wireCompatibility() throws Exception
	{
		UUID player = UUID.fromString("00000000-0000-0000-0000-000000000001");
		var messages =
			ClientIdProtocol.handshake(player, ClientIdProtocol.FIXTURE);
		check(messages.size() == 4);
		for(int i = 0; i < messages.size(); i++)
		{
			var payload = messages.get(i);
			String path = ClientIdProtocol.MESSAGES.get(i);
			check(payload.type().id().equals(ClientIdProtocol.id(path)));
			FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
			try
			{
				ClientIdProtocol.codec(path).encode(buf, payload);
				byte[] bytes = new byte[buf.readableBytes()];
				buf.getBytes(0, bytes);
				check(readSpigotString(bytes).equals(payload.value()));
				// Fabric's STRING_UTF8 delegates to FriendlyByteBuf.readUtf.
				check(buf.readUtf().equals(payload.value()));
				check(!buf.isReadable());
				buf.readerIndex(0);
				check(ClientIdProtocol.codec(path).decode(buf).equals(payload));
			}finally
			{
				check(buf.release());
			}
		}
		check(messages.get(0).value().equals(player.toString()));
		check(messages.get(2).value().equals("vanilla"));
		check(messages.get(3).value().equals("1.1.4"));
		for(String text : List.of("", "ÃƒÂ©".repeat(128), "a".repeat(32767)))
		{
			FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
			try
			{
				ClientIdProtocol.codec("packlist").encode(buf,
					new ClientIdProtocol.Text(ClientIdProtocol.type("packlist"),
						text));
				byte[] bytes = new byte[buf.readableBytes()];
				buf.getBytes(0, bytes);
				check(readSpigotString(bytes).equals(text));
			}finally
			{
				buf.release();
			}
		}
		for(boolean disabled : List.of(false, true))
		{
			FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
			try
			{
				ClientIdProtocol.CHARTS_CODEC.encode(buf,
					new ClientIdProtocol.Charts(disabled));
				check(buf.readableBytes() == 1);
				check(buf.getUnsignedByte(0) == (disabled ? 1 : 0));
				check(ClientIdProtocol.CHARTS_CODEC.decode(buf)
					.disabled() == disabled);
			}finally
			{
				buf.release();
			}
		}
		FriendlyByteBuf empty = new FriendlyByteBuf(Unpooled.buffer());
		try
		{
			try
			{
				ClientIdProtocol.CHARTS_CODEC.decode(empty);
				throw new AssertionError("Truncated charts accepted");
			}catch(IndexOutOfBoundsException expected)
			{
				checks++;
			}
		}finally
		{
			empty.release();
		}
	}
	
	/**
	 * The Spigot listener's VarInt + UTF-8 framing, independent of MC codecs.
	 */
	private static String readSpigotString(byte[] bytes) throws Exception
	{
		DataInputStream input =
			new DataInputStream(new ByteArrayInputStream(bytes));
		int length = 0;
		int count = 0;
		int part;
		do
		{
			part = input.readUnsignedByte();
			length |= (part & 127) << (7 * count++);
			if(count > 5)
				throw new AssertionError("Invalid VarInt");
		}while((part & 128) != 0);
		byte[] value = new byte[length];
		input.readFully(value);
		check(input.available() == 0);
		return new String(value, StandardCharsets.UTF_8);
	}
	
	private static void inventories()
	{
		ClientIdProtocol.validateInventory(ClientIdProtocol.FIXTURE);
		check(serverAccepts(String.join(",", ClientIdProtocol.FIXTURE)));
		for(List<String> invalid : List.of(List.<String> of(),
			List.of("clientid"),
			List.of("minecraft", "java", "fabricloader", "clientid"),
			List.of("minecraft", "java", "fabricloader", "fabric-api", "other"),
			List.of("minecraft", "java", "fabricloader", "clientid",
				"clientid"),
			List.of("minecraft", "java", "fabricloader", "clientid", "bad,id")))
		{
			try
			{
				ClientIdProtocol.validateInventory(invalid);
				throw new AssertionError("Invalid inventory accepted");
			}catch(IllegalArgumentException expected)
			{
				checks++;
			}
		}
		for(String rejected : List.of("", "clientid", "a,b,c,clientid",
			"a,b,c,d,e"))
			check(!serverAccepts(rejected));
	}
	
	/**
	 * Identical modlist guards in spigot/ModListPacketC2S and
	 * fabric/PacketListeners.
	 */
	private static boolean serverAccepts(String inventory)
	{
		if(inventory.isEmpty())
			return false;
		String[] mods = inventory.split(",");
		return mods.length >= 5 && Arrays.asList(mods).contains("clientid");
	}
	
	private static void lifecycle() throws Exception
	{
		var first = new ClientIdProtocol.Session();
		check(!first.receiveCharts(true));
		AtomicInteger started = new AtomicInteger();
		CountDownLatch go = new CountDownLatch(1);
		Thread[] racers = new Thread[8];
		for(int i = 0; i < racers.length; i++)
		{
			racers[i] = Thread.ofPlatform().start(() -> {
				try
				{
					go.await();
					if(first.start())
						started.incrementAndGet();
				}catch(InterruptedException e)
				{
					throw new AssertionError(e);
				}
			});
		}
		go.countDown();
		for(Thread racer : racers)
			racer.join();
		check(started.get() == 1);
		check(first.receiveCharts(true));
		check(Boolean.TRUE.equals(first.charts()));
		var second = new ClientIdProtocol.Session();
		check(second.charts() == null && second.start());
		first.close();
		first.close();
		check(!first.active() && !first.start() && first.charts() == null);
		check(!first.receiveCharts(false));
		check(second.active());
		second.fail();
		check(
			!second.active() && !second.start() && !second.receiveCharts(true));
	}
	
	private static void transport()
	{
		AtomicInteger disconnects = new AtomicInteger();
		EmbeddedChannel channel =
			new EmbeddedChannel(new VanillaSpoofOutboundHandler(packet -> null,
				disconnects::incrementAndGet));
		var payload = ClientIdProtocol
			.handshake(new UUID(0, 1), ClientIdProtocol.FIXTURE).getFirst();
		var promise = channel.newPromise();
		channel.pipeline().writeAndFlush(
			new ServerboundCustomPayloadPacket(payload), promise);
		check(promise.isSuccess() && channel.readOutbound() == null);
		// Non-packet buffers belong to the transport, not the payload filter.
		var bytes = Unpooled.buffer().writeByte(42);
		check(channel.writeOutbound(bytes));
		check(channel.readOutbound() == bytes && bytes.refCnt() == 1);
		check(bytes.release());
		channel.finishAndReleaseAll();
		check(disconnects.get() == 1);
		EmbeddedChannel passthrough = new EmbeddedChannel(
			new VanillaSpoofOutboundHandler(packet -> packet, () -> {}));
		var packet = new ServerboundCustomPayloadPacket(payload);
		check(passthrough.writeOutbound(packet));
		check(passthrough.readOutbound() == packet);
		passthrough.finishAndReleaseAll();
	}
	
	private static void policies()
	{
		var spoof = new net.wurstclient.other_features.VanillaSpoofOtf();
		var settings = spoof.getSettings();
		var enabled = (net.wurstclient.settings.CheckboxSetting)settings
			.get("clientid emulation");
		check(!enabled.isCheckedByDefault());
		check(settings.get("clientid authorised test servers") == null);
		var policy = (net.wurstclient.settings.EnumSetting<?>)settings
			.get("networking privacy policy");
		var connection = new net.minecraft.network.Connection(
			net.minecraft.network.protocol.PacketFlow.CLIENTBOUND);
		var other = new net.minecraft.network.Connection(
			net.minecraft.network.protocol.PacketFlow.CLIENTBOUND);
		var payload = ClientIdProtocol
			.handshake(new UUID(0, 1), ClientIdProtocol.FIXTURE).getFirst();
		var packet = new ServerboundCustomPayloadPacket(payload);
		var brand = new ServerboundCustomPayloadPacket(
			new net.minecraft.network.protocol.common.custom.BrandPayload(
				"fabric"));
		check(spoof.filterOutgoing(connection, brand) == brand);
		spoof.setEnabled(true);
		enabled.setChecked(true);
		spoof.filterOutgoing(connection,
			new net.minecraft.network.protocol.handshake.ClientIntentionPacket(
				777, "test.example", 1337,
				net.minecraft.network.protocol.handshake.ClientIntent.LOGIN));
		var charts = ClientIdProtocol.CHARTS.id();
		var unrelated =
			net.minecraft.resources.Identifier.parse("other:channel");
		var registration = new ServerboundCustomPayloadPacket(
			new net.fabricmc.fabric.impl.networking.RegistrationPayload(
				net.fabricmc.fabric.impl.networking.RegistrationPayload.REGISTER,
				List.of(charts, unrelated)));
		for(String mode : List.of("Conservative", "Balanced", "Strict"))
		{
			check(policy.setSelected(mode));
			var result = (ServerboundCustomPayloadPacket)spoof
				.filterOutgoing(connection, registration);
			var channels =
				((net.fabricmc.fabric.impl.networking.RegistrationPayload)result
					.payload()).channels();
			check(channels.contains(charts));
			check(channels.contains(unrelated) == !mode.equals("Strict"));
			check(spoof.filterOutgoing(other, packet) == null);
		}
		// The handshake may be registered in LOGIN, but payloads wait for PLAY.
		check(spoof.filterOutgoing(connection, packet) == null);
		spoof.onDisconnect(connection);
		spoof.onDisconnect(other);
		spoof.setEnabled(false);
		check(spoof.filterOutgoing(connection, brand) == brand);
	}
	
	private static void registrations()
	{
		var registry =
			net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl.SERVERBOUND_PLAY;
		check(!ClientIdEmulation.registerProtocol(true));
		check(registry.get(ClientIdProtocol.id("modcheck")) != null);
		check(!ClientIdEmulation.registerProtocol(false));
		var original = registry.get(ClientIdProtocol.id("modcheck"));
		check(original != null);
		check(!ClientIdEmulation.registerProtocol(false));
		check(registry.get(ClientIdProtocol.id("modcheck")) == original);
	}
	
	private static void check(boolean condition)
	{
		if(!condition)
			throw new AssertionError("Check " + (checks + 1) + " failed");
		checks++;
	}
}
