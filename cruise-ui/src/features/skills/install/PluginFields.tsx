import { cn } from "@/shared/ui/utils";
import { shortCommit } from "../library";
import type { MarketplacePlugin } from "../sourceTypes";
import { GitHubAddressField } from "./SourceFields";
import type { PluginSource } from "./usePluginSource";

const MARKETPLACE_HELP =
  "A public GitHub repository with a .claude-plugin/marketplace.json. Cruise installs a plugin's skills only, never its commands, agents, hooks or MCP servers.";

/**
 * The plugin source's fields: a Claude Code marketplace's address — Read lists its plugins — and the plugins, each with its
 * version, what it does and where its files are, to choose one of. One Cruise cannot install says why and cannot be chosen.
 */
export function PluginFields({ plugin, ids, disabled }: { plugin: PluginSource; ids: string; disabled: boolean }) {
  const { marketplace } = plugin;
  return (
    <div className="flex flex-col gap-3">
      <GitHubAddressField
        label="Marketplace address"
        help={MARKETPLACE_HELP}
        url={plugin.url}
        problem={plugin.urlProblem}
        helpId={`${ids}-marketplace-help`}
        disabled={disabled}
        onChange={plugin.changeUrl}
      />
      {plugin.reading && (
        <p role="status" className="text-[13px] text-gray-600">
          Cruise is reading the marketplace's plugins. Nothing is installed yet.
        </p>
      )}
      {plugin.error && (
        <p role="alert" className="whitespace-pre-line rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800">
          {plugin.error}
        </p>
      )}
      {marketplace && (
        <fieldset className="flex min-w-0 flex-col gap-2" disabled={disabled}>
          <legend className="mb-1 text-sm font-medium text-gray-700 [overflow-wrap:anywhere]">
            {marketplace.plugins.length === 0 ? `${marketplace.name} lists no plugin` : `Choose a plugin of ${marketplace.name}`}
            <span className="ml-2 font-normal text-gray-500">Commit {shortCommit(marketplace.commit)}</span>
          </legend>
          {marketplace.plugins.map((item, index) => (
            <PluginOption
              key={item.name}
              item={item}
              name={`${ids}-plugin`}
              reasonId={`${ids}-plugin-${index}`}
              checked={plugin.chosen === item.name}
              onChoose={() => plugin.choose(item.name)}
            />
          ))}
        </fieldset>
      )}
    </div>
  );
}

/** One plugin of the marketplace: a choice, or — when Cruise cannot install it — why not, beside it. */
function PluginOption({
  item,
  name,
  reasonId,
  checked,
  onChoose,
}: {
  item: MarketplacePlugin;
  name: string;
  reasonId: string;
  checked: boolean;
  onChoose: () => void;
}) {
  return (
    <label
      className={cn(
        "flex items-start gap-3 rounded-xl border px-4 py-3",
        checked ? "border-accent bg-accent-soft" : "border-gray-200",
        item.installable ? "cursor-pointer hover:bg-gray-50" : "cursor-not-allowed bg-surface-2",
      )}
    >
      <input
        type="radio"
        name={name}
        checked={checked}
        disabled={!item.installable}
        aria-describedby={item.installable ? undefined : reasonId}
        onChange={onChoose}
        className="mt-1"
      />
      <span className="min-w-0">
        <span className="flex flex-wrap items-baseline gap-x-2">
          <span className={cn("font-mono text-[13px] font-semibold [overflow-wrap:anywhere]", item.installable ? "text-gray-900" : "text-gray-600")}>{item.name}</span>
          {item.version && <span className="text-[13px] text-gray-500">{item.version}</span>}
        </span>
        {item.description && <span className="mt-0.5 block text-[13px] leading-snug text-gray-600">{item.description}</span>}
        <span className="mt-0.5 block text-xs text-gray-500 [overflow-wrap:anywhere]">{item.source}</span>
        {!item.installable && (
          <span id={reasonId} className="mt-1 block text-[13px] font-medium text-red-700">
            {item.reason ?? "Cruise cannot install it."}
          </span>
        )}
      </span>
    </label>
  );
}
