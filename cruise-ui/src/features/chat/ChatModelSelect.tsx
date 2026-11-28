import { ChevronDown } from "lucide-react";
import { cn } from "@/shared/ui/utils";
import type { ChatModels } from "./api";
import { decodeChoice, encodeChoice, firstChoice, type ChatModelChoice } from "./chatModel";

/**
 * The model a new chat is started on: every engine the project has connected that can answer a chat now — Claude, Codex,
 * Gemini — each with the models the platform offers for it and, first, the one its CLI takes by itself. An engine the
 * project has not connected is not here, nor are its models.
 */
export function ChatModelSelect({
  id,
  models,
  value,
  onChange,
  disabled,
  className,
}: {
  id: string;
  models: ChatModels;
  value: ChatModelChoice | null;
  onChange: (choice: ChatModelChoice) => void;
  disabled?: boolean;
  className?: string;
}) {
  const current = value ?? firstChoice(models);
  return (
    <span className={cn("relative block", className)}>
      <select
        id={id}
        value={current ? encodeChoice(current) : ""}
        disabled={disabled || models.engines.length === 0}
        onChange={(event) => onChange(decodeChoice(event.target.value))}
        className="input h-[var(--ctrl-h)] w-full appearance-none pr-8"
      >
        {models.engines.map((engine) => (
          <optgroup key={engine.id} label={engine.displayName}>
            <option value={encodeChoice({ engine: engine.id, model: null })}>{engine.displayName} — default model</option>
            {engine.models.map((model) => (
              <option key={model} value={encodeChoice({ engine: engine.id, model })}>
                {model}
              </option>
            ))}
          </optgroup>
        ))}
      </select>
      <ChevronDown className="pointer-events-none absolute right-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-gray-500" aria-hidden="true" />
    </span>
  );
}
