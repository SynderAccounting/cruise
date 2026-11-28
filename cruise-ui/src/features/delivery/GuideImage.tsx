/**
 * The guide's screenshots: the files in guide-images/, bundled with the portal. The guide names one by its path next to
 * the guide (`guide-images/task-card.png`), so the same Markdown shows it on GitHub too.
 */
const IMAGES = import.meta.glob<string>("./guide-images/*.png", { eager: true, query: "?url", import: "default" });

/** A screenshot the guide names: one of its own bundled files, never an address the text gives. Any other is its caption. */
export function GuideImage({ src, alt }: { src: string; alt: string }) {
  const url = IMAGES[`./${src.replace(/^\.\//, "")}`];
  if (!url) return <>{alt}</>;
  return <img src={url} alt={alt} loading="lazy" className="my-1 w-full rounded-lg border border-gray-200" />;
}
