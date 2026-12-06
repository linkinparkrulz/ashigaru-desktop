package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.io.Server;
import com.google.common.net.HostAndPort;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public enum PublicElectrumServer {

    TESTNET4_MEMPOOL_ONION("Mempool Space TOR (testnet4)", "ssl://mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion:40002", Network.TESTNET4);

    /**
     * Unsigned mainnet presets removed in favour of BIP47-verified Dojo Bay endpoints. Kept only so existing
     * installs still configured on one of them can be migrated cleanly to pick a verified Dojo or private server.
     */
    public static final Set<String> RETIRED_MAINNET_URLS = Set.of(
            "tcp://mocmguuik7rws4bclpcoz2ldfzesjolatrzggaxfl37hjpreap777yqd.onion:50001",
            "ssl://iuo6acfdicxhrovyqrekefh4rg2b7vgmzeeohc5cbwegawwhqpdxkgad.onion:50002",
            "tcp://kittycp2gatrqhlwpmbczk5rblw62enrpo2rzwtkfrrr27hq435d4vid.onion:50001",
            "tcp://fulcrum3li3ab37a5d4ew6yd2n4aepkebchddbpfn4ozvx57jcts2tqd.onion:50001"
    );

    PublicElectrumServer(String name, String url, Network network) {
        this.server = new Server(url, name);
        this.network = network;
    }

    public static final List<Network> SUPPORTED_NETWORKS = List.of(Network.MAINNET, Network.TESTNET, Network.SIGNET, Network.TESTNET4);

    private final Server server;
    private final Network network;

    public Server getServer() {
        return server;
    }

    public String getUrl() {
        return server.getUrl();
    }

    public Network getNetwork() {
        return network;
    }

    public static List<PublicElectrumServer> getServers() {
        return Arrays.stream(values()).filter(server -> server.network == Network.get()).collect(Collectors.toList());
    }

    public static boolean supportedNetwork() {
        return SUPPORTED_NETWORKS.contains(Network.get());
    }

    public static boolean isRetiredMainnetServer(Server server) {
        return server != null && RETIRED_MAINNET_URLS.contains(server.getUrl());
    }

    public static PublicElectrumServer fromServer(Server server) {
        for(PublicElectrumServer publicServer : values()) {
            if(publicServer.getServer().equals(server)) {
                return publicServer;
            }
        }

        return null;
    }

    public static boolean isPublicServer(HostAndPort hostAndPort) {
        for(PublicElectrumServer publicServer : values()) {
            if(publicServer.getServer().getHostAndPort().equals(hostAndPort)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        return server.getAlias();
    }
}
