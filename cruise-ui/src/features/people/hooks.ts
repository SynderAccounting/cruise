import axios from "axios";
import { useQuery } from "@tanstack/react-query";
import { projectPeopleApi } from "./api";

/** The tab's project's People list. `ProjectScope` drops it with every other answer when the tab's project changes. */
export const PROJECT_PEOPLE_KEY = ["project", "people"];

export function useProjectPeople(enabled = true) {
  return useQuery({
    queryKey: PROJECT_PEOPLE_KEY,
    queryFn: projectPeopleApi.list,
    enabled,
    // A refusal is an answer, not a hiccup: asking again changes nothing.
    retry: (failures, error) => !(axios.isAxiosError(error) && error.response?.status === 403) && failures < 1,
  });
}
