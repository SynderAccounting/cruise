import { ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { useSkillLibrary } from "../hooks";
import { InstallActions } from "./InstallActions";
import { InstalledStep } from "./InstalledStep";
import { InstallSteps } from "./InstallSteps";
import { ReviewStep } from "./ReviewStep";
import { SourceStep } from "./SourceStep";
import { useInstallFlow, type InstallStage } from "./useInstallFlow";

const STEP_INDEX = { source: 0, review: 1, installed: 2 } satisfies Record<InstallStage["step"], number>;

/**
 * Install skill, in three steps. Source: a public GitHub repository's address, a .zip, or a Claude Code marketplace's address
 * and the plugin chosen of it, and the collection's name — the repository's, "Your own" or the plugin's, until it is typed;
 * Read sends it, and the server reads every SKILL.md in it, installing nothing. What it holds: the skills, each with its
 * description, whether it runs a script, its marks to set — the phases suggested for it, Runs tests — and the ones that
 * could not be installed, with why; whether the collection may need setup on the server. Install installs what was looked
 * at: a repository or a plugin at the commit read, refused when it has moved on since — then Read again shows what it holds
 * now. A refusal is shown in place, as the server words it, and the step stays for another try — so the dialog stays open
 * while an install runs: closed, it would show neither what was installed nor why nothing was.
 */
export function InstallSkillDialog({ taken, onClose }: { taken: readonly string[]; onClose: () => void }) {
  const flow = useInstallFlow(taken);
  const library = useSkillLibrary();
  const { stage } = flow;
  return (
    <ResponsiveDialog
      title="Install skill"
      width={640}
      onClose={onClose}
      holdOpen={flow.installing ? "Wait for the install to finish" : null}
      footer={<InstallActions flow={flow} onClose={onClose} />}
    >
      <InstallSteps current={STEP_INDEX[stage.step]} />
      {stage.step === "source" ? (
        <SourceStep flow={flow} />
      ) : stage.step === "review" ? (
        <ReviewStep flow={flow} preview={stage.preview} source={stage.source} />
      ) : (
        // The library read again after the install holds the collection as the page lists it; the server's answer stands in.
        <InstalledStep collection={library.data?.collections.find((c) => c.id === stage.collection.id) ?? stage.collection} />
      )}
    </ResponsiveDialog>
  );
}
