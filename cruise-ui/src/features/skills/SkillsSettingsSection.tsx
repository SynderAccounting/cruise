import { SkillLibraryView } from "./SkillLibraryView";

/**
 * Organization settings → Skills: the organization's library of skills — the know-how a phase's agent session can use — a
 * collection at a time ([SkillLibraryView]), under the section's heading, which takes the focus as the section opens. Each
 * project maps the skills to its phases in its own settings, under Phases & skills.
 */
export function SkillsSettingsSection() {
  return (
    <section aria-labelledby="settings-section-title" className="flex flex-col gap-5">
      <SkillLibraryView
        intro={
          <>
            <h2 id="settings-section-title" tabIndex={-1} className="text-xl font-semibold text-gray-900 outline-none">
              Skills
            </h2>
            <p className="mt-1 text-sm text-gray-600">
              Ready-made know-how a phase's agent session can use: an investigation routine, a plan review, test-driven development. Install them here once;
              each project picks the phases that use them, in its settings under Phases & skills.
            </p>
          </>
        }
      />
    </section>
  );
}
