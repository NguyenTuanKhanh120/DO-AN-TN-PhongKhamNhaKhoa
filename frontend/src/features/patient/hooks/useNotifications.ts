import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState } from "react";
import { useAuth } from "@/contexts/AuthContext";
import * as service from "../services/notification-service";

export function useNotifications(page: number) {
  const { isLocked, user } = useAuth();
  return useQuery({ queryKey: ["patient", "notifications", user?.id, page], queryFn: () => service.getNotifications(page), enabled: user?.role === "PATIENT" && !isLocked, refetchInterval: 30000 });
}
export function useUnreadNotificationCount() {
  const { isLocked, user } = useAuth();
  return useQuery({ queryKey: ["patient", "notifications", user?.id, "unread-count"], queryFn: service.getUnreadNotificationCount, enabled: user?.role === "PATIENT" && !isLocked, refetchInterval: 30000 });
}

export function useNotificationPreview(count: number | undefined) {
  const previousCount = useRef<number | undefined>(undefined);
  const [previewCount, setPreviewCount] = useState<number | null>(null);

  useEffect(() => {
    if (count === undefined) return;
    const increased = count > 0 && (previousCount.current === undefined || count > previousCount.current);
    previousCount.current = count;
    if (count === 0) setPreviewCount(null);
    else if (increased) setPreviewCount(count);
  }, [count]);

  useEffect(() => {
    if (previewCount === null) return;
    const timer = window.setTimeout(() => setPreviewCount(null), 5000);
    return () => window.clearTimeout(timer);
  }, [previewCount]);

  return {
    previewVisible: previewCount !== null && (count ?? 0) > 0,
    dismissPreview: () => setPreviewCount(null),
  };
}

export function useMarkNotificationRead() {
  const client = useQueryClient();
  return useMutation({ mutationFn: service.markNotificationRead, onSuccess: async () => {
    await client.invalidateQueries({ queryKey: ["patient", "notifications"] });
  } });
}
