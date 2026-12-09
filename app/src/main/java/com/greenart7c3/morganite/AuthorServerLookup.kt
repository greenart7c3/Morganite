package com.greenart7c3.morganite

import com.greenart7c3.morganite.data.SettingsStore
import com.greenart7c3.morganite.logs.MorganiteLog
import com.vitorpamplona.quartz.nip01Core.relay.client.NostrClient
import com.vitorpamplona.quartz.nip01Core.relay.client.accessories.fetchFirst
import com.vitorpamplona.quartz.nip01Core.relay.filters.Filter
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.isDialableFromOthers
import com.vitorpamplona.quartz.nip01Core.relay.sockets.okhttp.BasicOkHttpWebSocket
import com.vitorpamplona.quartz.nip65RelayList.AdvertisedRelayListEvent
import com.vitorpamplona.quartz.nipB7Blossom.BlossomServersEvent
import java.util.concurrent.atomic.AtomicInteger

internal class AuthorServerLookup(
    private val settingsStore: SettingsStore,
    private val torClients: TorHttpClients,
) {
    private val socketBuilder = BasicOkHttpWebSocket.Builder { _ -> torClients.relayClient() }
    private val nostrClient = NostrClient(socketBuilder)
    private val activeLookups = AtomicInteger(0)

    private val fallbackRelays = listOf(
        NormalizedRelayUrl("wss://nostr.land"),
        NormalizedRelayUrl("wss://nos.lol"),
        NormalizedRelayUrl("wss://relay.damus.io"),
    )

    suspend fun fetchAuthorServers(pubkey: String): List<String> {
        MorganiteLog.d(Morganite.TAG, "Fetching author servers for $pubkey")
        val needsTor = settingsStore.settings.value.useTor
        activeLookups.incrementAndGet()
        return try {
            if (needsTor) torClients.ensureTorReady()
            val inboxRelays = fetchInboxRelays(pubkey)
            val queryRelays = (inboxRelays + fallbackRelays).distinct()
            val event = nostrClient.fetchFirst(
                filters = queryRelays.associateWith {
                    listOf(
                        Filter(
                            kinds = listOf(BlossomServersEvent.KIND),
                            authors = listOf(pubkey),
                            limit = 1,
                        ),
                    )
                },
            )
            val servers = (event as? BlossomServersEvent)?.servers() ?: emptyList()
            MorganiteLog.d(Morganite.TAG, "Found ${servers.size} servers for $pubkey")
            servers
        } finally {
            disconnectWhenLastLookupFinishes()
        }
    }

    fun disconnect() {
        nostrClient.disconnect()
    }

    private suspend fun fetchInboxRelays(pubkey: String): List<NormalizedRelayUrl> {
        MorganiteLog.d(Morganite.TAG, "Fetching inbox relays for $pubkey")
        val event = nostrClient.fetchFirst(
            filters = fallbackRelays.associateWith {
                listOf(
                    Filter(
                        kinds = listOf(AdvertisedRelayListEvent.KIND),
                        authors = listOf(pubkey),
                        limit = 1,
                    ),
                )
            },
        )
        val relays = (event as? AdvertisedRelayListEvent)?.allReadRelaysNorm()?.filter { it.isDialableFromOthers() } ?: emptyList()
        MorganiteLog.d(Morganite.TAG, "Found ${relays.size} inbox relays for $pubkey")
        return relays
    }

    private fun disconnectWhenLastLookupFinishes() {
        if (activeLookups.decrementAndGet() == 0) {
            MorganiteLog.d(Morganite.TAG, "No author lookups in flight, disconnecting nostr client")
            nostrClient.disconnect()
        }
    }
}
