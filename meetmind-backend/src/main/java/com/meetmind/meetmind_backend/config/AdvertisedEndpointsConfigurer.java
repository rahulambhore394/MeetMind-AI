package com.meetmind.meetmind_backend.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Resolves the media endpoints handed to clients — the LiveKit WebSocket URL and the TURN relay
 * URL — from one public host, and reports the ones a phone cannot reach.
 *
 * <p>Container networking makes this easy to get wrong: {@code ws://livekit:7880} and
 * {@code turn:coturn:3478} are valid inside the compose network and resolve nowhere else, so a
 * phone would be told to connect to a host that does not exist for it. When
 * {@code MEETMIND_PUBLIC_HOST} is supplied, blank endpoints are derived from it. When it is
 * absent the explicitly configured values are left alone, which keeps deployments that point at
 * an external provider working, and keeps local runs limited to direct peer paths.
 *
 * <p><b>Secure mode.</b> A release build of the Android app refuses cleartext at the network
 * layer, so an {@code ws://}/{@code turn:} pair derived from the public host would be rejected by
 * the client before a single packet left the device. {@code meetmind.media.secure} therefore
 * switches the derived defaults to {@code wss://} and {@code turns:}, and turns the previous
 * silent fallbacks into startup failures: a production instance that advertises an unencrypted or
 * unauthenticated relay is misconfigured, and failing at boot is far cheaper than debugging calls
 * that quietly never connect.
 */
@Component
public class AdvertisedEndpointsConfigurer {

    private static final Logger log = LoggerFactory.getLogger(AdvertisedEndpointsConfigurer.class);

    /** Addresses reachable only from this machine or from inside the Docker network. */
    private static final Set<String> LOCAL_ONLY_HOSTS = Set.of(
            "127.0.0.1", "localhost", "0.0.0.0", "::1", "host.docker.internal",
            "livekit", "coturn", "backend", "postgres", "redis");

    /**
     * Dev-only relay credentials, kept only so a local compose run has a working TURN server.
     * They are never applied when {@code meetmind.media.secure} is on.
     */
    private static final String DEV_TURN_USERNAME = "meetmind";
    private static final String DEV_TURN_CREDENTIAL = "meetmind";

    private final WebRtcProperties webRtcProperties;
    private final LiveKitProperties liveKitProperties;

    @Value("${meetmind.public-host:}")
    private String publicHost;

    /** When true, derived endpoints use TLS schemes and blank secrets are a startup error. */
    @Value("${meetmind.media.secure:false}")
    private boolean secureMedia;

    /** LiveKit TLS port used when the URL has to be derived (443 behind an ingress, 7880 direct). */
    @Value("${meetmind.media.livekit-tls-port:443}")
    private int liveKitTlsPort;

    /** TURN over TLS port used when the URL has to be derived (coturn's TLS default). */
    @Value("${meetmind.media.turn-tls-port:5349}")
    private int turnTlsPort;

    public AdvertisedEndpointsConfigurer(WebRtcProperties webRtcProperties,
                                         LiveKitProperties liveKitProperties) {
        this.webRtcProperties = webRtcProperties;
        this.liveKitProperties = liveKitProperties;
    }

    @PostConstruct
    void resolve() {
        String host = publicHost == null ? "" : publicHost.trim();

        if (secureMedia) {
            applySecureDefaults(host);
        } else {
            applyLocalDefaults(host);
        }

        log.info("Endpoints advertised to clients{}: livekit={}, turn={}",
                secureMedia ? " (secure mode)" : "",
                display(liveKitProperties.getUrl()),
                isBlank(webRtcProperties.getTurnUrl()) ? "(none — direct peer paths only)" : webRtcProperties.getTurnUrl());

        warnIfLocalOnly("livekit.url", hostOf(liveKitProperties.getUrl()));
        warnIfLocalOnly("webrtc.turn-url", hostOf(webRtcProperties.getTurnUrl()));
    }

    /**
     * Production path: only TLS endpoints may be advertised, and the relay must carry real
     * credentials. Everything that used to be silently defaulted is now an explicit failure.
     */
    private void applySecureDefaults(String host) {
        if (isBlank(liveKitProperties.getUrl())) {
            requireHost(host, "livekit.url (LIVEKIT_URL)");
            liveKitProperties.setUrl("wss://" + host + (liveKitTlsPort == 443 ? "" : ":" + liveKitTlsPort));
        } else {
            requireSecureScheme("livekit.url", liveKitProperties.getUrl(), "wss://");
        }

        if (isBlank(webRtcProperties.getTurnUrl())) {
            requireHost(host, "webrtc.turn-url (WEBRTC_TURN_URL)");
            webRtcProperties.setTurnUrl("turns:" + host + ":" + turnTlsPort + "?transport=tcp");
        } else {
            requireSecureScheme("webrtc.turn-url", webRtcProperties.getTurnUrl(), "turns:");
        }

        // A relay without credentials accepts anyone who reads the configuration, and coturn
        // refuses anonymous allocations in practice — so an unauthenticated TURN endpoint is a
        // broken deployment either way.
        if (isBlank(webRtcProperties.getTurnUsername()) || isBlank(webRtcProperties.getTurnCredential())) {
            throw new IllegalStateException(
                    "meetmind.media.secure=true requires WEBRTC_TURN_USERNAME and WEBRTC_TURN_CREDENTIAL. "
                            + "The development fallback credentials are never used in secure mode.");
        }
    }

    /** Local/compose path: derive plain endpoints, and keep the local relay usable. */
    private void applyLocalDefaults(String host) {
        if (host.isEmpty()) {
            return;
        }
        if (isBlank(webRtcProperties.getTurnUrl())) {
            webRtcProperties.setTurnUrl("turn:" + host + ":3478?transport=udp");
        }
        if (isBlank(webRtcProperties.getTurnUsername())) {
            webRtcProperties.setTurnUsername(DEV_TURN_USERNAME);
        }
        if (isBlank(webRtcProperties.getTurnCredential())) {
            webRtcProperties.setTurnCredential(DEV_TURN_CREDENTIAL);
        }
        if (isBlank(liveKitProperties.getUrl())) {
            liveKitProperties.setUrl("ws://" + host + ":7880");
        }
    }

    private void requireHost(String host, String property) {
        if (host.isEmpty()) {
            throw new IllegalStateException(
                    property + " is not set and MEETMIND_PUBLIC_HOST is empty, so no media endpoint can be "
                            + "advertised. Set the endpoint directly or supply the public host.");
        }
    }

    private void requireSecureScheme(String property, String value, String expectedPrefix) {
        if (!value.trim().toLowerCase().startsWith(expectedPrefix)) {
            throw new IllegalStateException(
                    property + " is '" + value + "' but meetmind.media.secure=true requires it to start with '"
                            + expectedPrefix + "'. Clients reject cleartext media endpoints in a release build.");
        }
    }

    private void warnIfLocalOnly(String property, String host) {
        if (isBlank(host) || !LOCAL_ONLY_HOSTS.contains(host.toLowerCase())) {
            return;
        }
        log.warn("{} advertises '{}', which only this machine (or the Docker network) can reach. "
                        + "Clients on another device will fail to connect media; set MEETMIND_PUBLIC_HOST "
                        + "to this machine's LAN or public address.",
                property, host);
    }

    private String display(String value) {
        return isBlank(value) ? "(none)" : value;
    }

    /** Extracts the hostname from a ws://, wss://, turn:, turns:, stun: or plain host:port URL. */
    static String hostOf(String url) {
        if (isBlank(url)) {
            return "";
        }
        String value = url.trim();
        // Two shapes to strip: "ws://host:port" and the URI-scheme style "turn:host:port".
        int schemeEnd = value.indexOf("://");
        if (schemeEnd >= 0) {
            value = value.substring(schemeEnd + 3);
        } else {
            for (String scheme : new String[]{"turns:", "turn:", "stuns:", "stun:"}) {
                if (value.regionMatches(true, 0, scheme, 0, scheme.length())) {
                    value = value.substring(scheme.length());
                    break;
                }
            }
        }
        value = value.replaceFirst("^/+", "");
        int cut = value.length();
        int slash = value.indexOf('/');
        if (slash >= 0 && slash < cut) {
            cut = slash;
        }
        int query = value.indexOf('?');
        if (query >= 0 && query < cut) {
            cut = query;
        }
        value = value.substring(0, cut);
        int colon = value.lastIndexOf(':');
        if (colon > 0) {
            value = value.substring(0, colon);
        }
        return value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}