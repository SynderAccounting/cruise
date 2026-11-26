import axios from "axios";
import { useAuth } from "../hooks/useAuth";
import { authApi, type UserResponse } from "./auth";

/** The wait before a failed read of the person is tried again; it doubles with each failure, up to the longest. */
const FIRST_RETRY_MS = 2_000;
const LONGEST_RETRY_MS = 15_000;

/** The latest read: only its outcome counts. */
let latest = 0;
let retry: ReturnType<typeof setTimeout> | undefined;
let retryDelay = FIRST_RETRY_MS;

/**
 * Reads the signed-in person into the store, and answers them: null when the read failed or a later one took its place.
 * A server that gives no answer or fails — a deploy restarts it for up to two minutes — is asked again in the background,
 * after 2 s and then twice as long each time, up to 15 s, until it answers; meanwhile the store says the person is
 * unreachable. A 401 is not tried again: the API client refreshes the session, or signs the person out.
 */
export function readMe(): Promise<UserResponse | null> {
  clearTimeout(retry);
  const read = ++latest;
  const readAt = Date.now();
  return authApi.me().then(
    (user) => {
      if (read !== latest) return null;
      retryDelay = FIRST_RETRY_MS;
      useAuth.getState().setUser(user, readAt);
      return user;
    },
    (error: unknown) => {
      if (read !== latest) return null;
      useAuth.getState().setUserUnreachable();
      const status = axios.isAxiosError(error) ? error.response?.status : undefined;
      if (status === undefined || status >= 500) {
        retry = setTimeout(readMe, retryDelay);
        retryDelay = Math.min(retryDelay * 2, LONGEST_RETRY_MS);
      }
      return null;
    },
  );
}

/** Stops reading the person — they signed out, say: a read under way is let go, and none is tried again. */
export function stopReadingMe(): void {
  latest += 1;
  clearTimeout(retry);
  retryDelay = FIRST_RETRY_MS;
}
