import { createContext, useContext, useEffect, useMemo, useRef, useState, useCallback } from "react";
import type { ReactNode } from "react";
import { Client } from "@stomp/stompjs";
import type { StompSubscription } from "@stomp/stompjs";
import { freshAccessToken } from "../api/client";
import { projectAccessLost } from "../api/projectAccess";
import { useAuth } from "./useAuth";
import type { UserResponse } from "../api/auth";

// Resolve WS URL: VITE_WS_URL overrides, otherwise use same-origin /ws (Vite proxies to backend in dev).
const DEFAULT_WS_URL = `${window.location.protocol === "https:" ? "wss:" : "ws:"}//${window.location.host}/ws`;

type Handler = (body: unknown) => void;

interface WsContextValue {
  connected: boolean;
  subscribe: (destination: string, handler: Handler) => () => void;
}

const WsContext = createContext<WsContextValue | null>(null);

interface PendingSub {
  destination: string;
  handler: Handler;
  unsubRef: { current: (() => void) | null };
}

/**
 * Whom the live connection is for: the signed-in person, while there is an access token. Not the token itself — a refresh
 * changes that every hour, and each CONNECT reads the token of the moment anyway (`beforeConnect`).
 */
function connectionOwner(state: { accessToken: string | null; user: UserResponse | null }): string | null {
  return state.accessToken ? (state.user?.id ?? null) : null;
}

export function WebSocketProvider({ children }: { children: ReactNode }) {
  // A refreshed token keeps the connection; a sign-out ends it. Another person never takes it over: an account change
  // loads the page afresh.
  const owner = useAuth(connectionOwner);
  const clientRef = useRef<Client | null>(null);
  const pendingRef = useRef<PendingSub[]>([]);
  const activeSubsRef = useRef<Map<PendingSub, StompSubscription>>(new Map());
  const [connected, setConnected] = useState(false);

  // The client is raised only while something is actually subscribed. A page with no live surface must
  // not hold a connection nobody reads — and where a proxy strips the upgrade handshake, an unread
  // client is not free: stompjs retries it every `reconnectDelay` for as long as the tab stays open.
  const [wanted, setWanted] = useState(false);
  const subCountRef = useRef(0);
  const releaseTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const retain = useCallback(() => {
    subCountRef.current += 1;
    if (releaseTimerRef.current) {
      clearTimeout(releaseTimerRef.current);
      releaseTimerRef.current = null;
    }
    if (subCountRef.current === 1) setWanted(true);
  }, []);

  const release = useCallback(() => {
    subCountRef.current = Math.max(0, subCountRef.current - 1);
    if (subCountRef.current > 0) return;
    if (releaseTimerRef.current) clearTimeout(releaseTimerRef.current);
    // A re-subscribe drops the count to zero for one tick (the subscribe effect re-runs on reconnect,
    // and twice over in StrictMode), so wait before tearing the connection down — otherwise that round
    // trip thrashes it.
    releaseTimerRef.current = setTimeout(() => {
      releaseTimerRef.current = null;
      if (subCountRef.current === 0) setWanted(false);
    }, 3_000);
  }, []);

  useEffect(() => () => {
    if (releaseTimerRef.current) clearTimeout(releaseTimerRef.current);
  }, []);

  useEffect(() => {
    if (!owner || !wanted) {
      clientRef.current?.deactivate();
      clientRef.current = null;
      setConnected(false);
      return;
    }

    const client = new Client({
      brokerURL: import.meta.env.VITE_WS_URL || DEFAULT_WS_URL,
      // Read before every CONNECT, the first and each reconnect: stompjs sends the headers it holds, and the portal
      // refuses a CONNECT whose access token has expired. Headers fixed when the client was made would keep every
      // reconnect after the token's hour refused until some API call happened to refresh it.
      beforeConnect: async (stomp) => {
        const token = await freshAccessToken();
        stomp.connectHeaders = token ? { Authorization: `Bearer ${token}` } : {};
      },
      reconnectDelay: 5000,
      heartbeatIncoming: 15_000,
      heartbeatOutgoing: 15_000,
      onConnect: () => {
        setConnected(true);
        // Flush any pending subscriptions queued before CONNECTED arrived.
        const pending = pendingRef.current.slice();
        pendingRef.current = [];
        pending.forEach((p) => activate(client, p));
      },
      onDisconnect: () => setConnected(false),
      onStompError: (frame) => {
        setConnected(false);
        // A topic refused — the server's 403 in its words: perhaps this tab's project is out of the person's reach now.
        if (frame.headers.message === "Access denied") projectAccessLost("topic");
      },
      onWebSocketClose: () => setConnected(false),
    });

    client.activate();
    clientRef.current = client;

    return () => {
      activeSubsRef.current.forEach((sub) => { try { sub.unsubscribe(); } catch { /* ignore */ } });
      activeSubsRef.current.clear();
      client.deactivate();
      clientRef.current = null;
      setConnected(false);
    };
  }, [owner, wanted]);

  const activate = (client: Client, pending: PendingSub) => {
    const sub = client.subscribe(pending.destination, (message) => {
      let body: unknown;
      try { body = JSON.parse(message.body); } catch { body = message.body; }
      pending.handler(body);
    });
    activeSubsRef.current.set(pending, sub);
    pending.unsubRef.current = () => {
      try { sub.unsubscribe(); } catch { /* ignore */ }
      activeSubsRef.current.delete(pending);
    };
  };

  const subscribe = useCallback((destination: string, handler: Handler) => {
    retain();
    const unsubRef: { current: (() => void) | null } = { current: null };
    const pending: PendingSub = { destination, handler, unsubRef };

    const client = clientRef.current;
    if (client?.connected) {
      activate(client, pending);
    } else {
      pendingRef.current.push(pending);
      unsubRef.current = () => {
        pendingRef.current = pendingRef.current.filter((p) => p !== pending);
      };
    }

    let released = false;
    return () => {
      if (released) return;
      released = true;
      const unsub = unsubRef.current;
      if (unsub) unsub();
      release();
    };
  }, [retain, release]);

  // The same value while nothing in it changes: every subscriber reads it, and a new object would re-render them all.
  const value = useMemo(() => ({ connected, subscribe }), [connected, subscribe]);
  return <WsContext.Provider value={value}>{children}</WsContext.Provider>;
}

export function useWebSocket(): WsContextValue {
  const ctx = useContext(WsContext);
  if (!ctx) throw new Error("useWebSocket must be used inside <WebSocketProvider>");
  return ctx;
}

/**
 * Subscribes to a STOMP destination for the lifetime of the calling component.
 * Handler is stable across renders via ref — no need to memoize in the caller.
 * Re-subscribes when `destination` changes or when the underlying client reconnects.
 *
 * This is also what raises the connection: the provider connects on the first subscription and
 * disconnects shortly after the last one goes away, so mounting a subscriber is not free.
 */
export function useWebSocketSubscribe(destination: string | null, handler: Handler) {
  const { subscribe, connected } = useWebSocket();
  const handlerRef = useRef(handler);
  handlerRef.current = handler;

  useEffect(() => {
    if (!destination) return;
    const unsub = subscribe(destination, (body) => handlerRef.current(body));
    return unsub;
  }, [destination, subscribe, connected]);
}
