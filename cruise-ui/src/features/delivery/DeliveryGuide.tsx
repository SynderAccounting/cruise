import { HowToUseModal } from "@/shared/ui/HowToUseModal";
import { useGuideParts } from "@/features/guide/hooks";
import { DELIVERY_GUIDE_TITLE, withCliInstall } from "@/features/guide/guideText";
// The guide is a real markdown file in the repo, inlined at build time — the popup renders it as-is.
import deliveryGuide from "./delivery-guide.md?raw";
import { GuideImage } from "./GuideImage";
import { withoutQaChapters, withoutTableMarkers } from "./guideChapters";

/**
 * The delivery guide in its popup: its text, its screenshots and the parts the platform's administrator wrote. Its own
 * piece of code, downloaded the first time the guide opens rather than with the Delivery page — the text alone is about
 * 150 KB. An organization without QA is not shown the QA chapters.
 */
export function DeliveryGuide({ qa, onClose }: { qa: boolean; onClose: () => void }) {
  const { data: guideParts } = useGuideParts();
  return (
    <HowToUseModal
      title={DELIVERY_GUIDE_TITLE}
      content={withCliInstall(withoutTableMarkers(qa ? deliveryGuide : withoutQaChapters(deliveryGuide)), guideParts?.cliInstall)}
      renderImage={(src, alt) => <GuideImage src={src} alt={alt} />}
      onClose={onClose}
    />
  );
}
