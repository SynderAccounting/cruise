import { useState } from "react";
import { apiErrorMessage } from "@/shared/api/errorMessage";
import { useReadMarketplace } from "../hooks";
import { NOT_A_REPOSITORY, githubAddress, githubRepository } from "../library";

/**
 * Install skill's plugin source: a Claude Code marketplace's address, the marketplace read — its plugins, each one Cruise can
 * install or not, and why — and the plugin chosen of it. What was read stands while the address names that marketplace; a
 * plugin Cruise cannot install cannot be chosen. A refusal is kept to be shown in place, as the server words it.
 */
export function usePluginSource() {
  const market = useReadMarketplace();
  const [url, setUrl] = useState("");
  const [chosen, setChosen] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const repository = githubRepository(url);
  // The address as the server takes it, whatever was pasted after it: a slash, `.git`.
  const address = repository ? githubAddress(repository) : null;
  const read = market.data;
  const marketplace = read && address && read.url.toLowerCase() === address.toLowerCase() ? read : null;
  const plugin = marketplace?.plugins.find((item) => item.name === chosen && item.installable) ?? null;

  const readMarketplace = () => {
    if (!address || market.isPending) return;
    setError(null);
    setChosen(null);
    market.mutate(address, { onError: (e) => setError(apiErrorMessage(e, "The marketplace could not be read.")) });
  };

  const changeUrl = (next: string) => {
    setUrl(next);
    setError(null);
  };

  const choose = (name: string) => {
    if (marketplace?.plugins.some((item) => item.name === name && item.installable)) setChosen(name);
  };

  return {
    url,
    changeUrl,
    urlProblem: url.trim() !== "" && !repository ? NOT_A_REPOSITORY : null,
    address,
    marketplace,
    chosen: plugin?.name ?? null,
    choose,
    readMarketplace,
    reading: market.isPending,
    error,
  };
}

export type PluginSource = ReturnType<typeof usePluginSource>;
