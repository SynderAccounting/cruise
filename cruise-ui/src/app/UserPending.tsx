import { useState } from "react";
import { readMe } from "@/shared/api/me";
import { useAuth } from "@/shared/hooks/useAuth";
import { PageSkeleton } from "@/shared/ui/Skeleton";

/**
 * In the place of a page that needs the person read before it can decide what to open: a skeleton while they are being
 * read; once a read has failed — the server is restarting, say — a note that says so, with a way to try again at once.
 * The read is tried again in the background meanwhile, and the page goes on as soon as one succeeds.
 */
export function UserPending() {
  const unreachable = useAuth((s) => s.userUnreachable);
  const [trying, setTrying] = useState(false);
  if (!unreachable) return <PageSkeleton />;
  return (
    <div className="max-w-xl py-12">
      <p className="text-sm text-gray-700">Could not reach Cruise. It may be restarting.</p>
      <button
        type="button"
        disabled={trying}
        onClick={() => {
          setTrying(true);
          void readMe().finally(() => setTrying(false));
        }}
        className="mt-3 text-sm font-medium text-blue-700 hover:text-blue-900 disabled:text-gray-400"
      >
        {trying ? "Trying…" : "Try again"}
      </button>
    </div>
  );
}
