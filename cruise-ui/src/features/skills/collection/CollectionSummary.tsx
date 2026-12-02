import { ExternalLink } from "lucide-react";
import { accessLabel, formatDay, shortCommit, sizeText, sourceKind, sourceLinks } from "../library";
import { Pill, Warning } from "../parts";
import type { SkillCollection } from "../types";

/**
 * A collection's card head: its name and where it came from — the repository and the commit it was read at, a plugin's
 * marketplace and the plugin, or an uploaded archive — who installed it and when it last updated, its size and the
 * projects it is for; then whether it may need setup on the server, and why it is not installed, or why its last update
 * failed — it stays as it was. [headingId] names the card.
 */
export function CollectionSummary({ collection, headingId }: { collection: SkillCollection; headingId: string }) {
  const links = sourceLinks(collection);
  const installed = formatDay(collection.installedAt);
  const updated = formatDay(collection.updatedAt);
  // A collection that stays installed after an update failed keeps why on it, until an update works.
  const lastUpdateFailed = collection.status === "READY" ? collection.error : null;
  return (
    <div className="min-w-0 flex-[1_1_280px]">
      <div className="flex flex-wrap items-center gap-2">
        <h2 id={headingId} className="text-base font-semibold text-gray-900 [overflow-wrap:anywhere]">
          {collection.name}
        </h2>
        <Pill>{sourceKind(collection)}</Pill>
        {collection.status === "FAILED" && <Pill tone="red">Not installed</Pill>}
      </div>
      <p className="mt-1 flex flex-wrap gap-x-3 gap-y-0.5 text-[13px] text-gray-600 [overflow-wrap:anywhere]">
        {links ? (
          <a href={links.repository} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 text-link hover:underline">
            {links.label}
            <ExternalLink className="h-3 w-3" aria-hidden="true" />
          </a>
        ) : (
          <span>{collection.sourceType === "ARCHIVE" ? "Uploaded archive" : collection.sourceUrl}</span>
        )}
        {collection.pluginName && <span>Plugin {collection.pluginName}</span>}
        {collection.sourceRef &&
          (links?.commit ? (
            <a href={links.commit} target="_blank" rel="noopener noreferrer" className="text-link hover:underline">
              Commit {shortCommit(collection.sourceRef)}
            </a>
          ) : (
            <span>Commit {shortCommit(collection.sourceRef)}</span>
          ))}
        {(installed || collection.installedBy) && (
          <span>
            Installed{installed && ` ${installed}`}
            {collection.installedBy && ` by ${collection.installedBy}`}
          </span>
        )}
        {updated && <span>Updated {updated}</span>}
        {collection.sizeBytes > 0 && <span>{sizeText(collection.sizeBytes)}</span>}
      </p>
      <p className="mt-0.5 text-[13px] text-gray-600 [overflow-wrap:anywhere]">
        For <span className="font-medium text-gray-900">{accessLabel(collection)}</span>
      </p>
      {collection.needsSetup && <Warning>May need setup on the server: it has a setup script, which Cruise does not run.</Warning>}
      {collection.status === "FAILED" && collection.error && <Warning tone="red">{collection.error}</Warning>}
      {lastUpdateFailed && <Warning tone="red">{`The last update failed, so it stays as it was. ${lastUpdateFailed}`}</Warning>}
    </div>
  );
}
