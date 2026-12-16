import { useState } from "react";
import { Link } from "react-router-dom";
import { AsyncStateView } from "@/components/common/AsyncStateView";
import { PageHeader } from "@/components/common/PageHeader";
import { Button } from "@/components/ui/Button";
import { Card } from "@/components/ui/Card";
import { Pagination } from "@/components/ui/Pagination";
import { getApiErrorMessage } from "@/services/api/errors";
import { formatDateTime } from "@/utils/format";
import { useMarkNotificationRead, useNotifications } from "../hooks/useNotifications";

export default function NotificationsPage() {
  const [page, setPage] = useState(0);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const query = useNotifications(page);
  const markRead = useMarkNotificationRead();
  const openNotification = async (id: string, unread: boolean) => {
    setSelectedId(id);
    if (unread) await markRead.mutateAsync(id).catch(() => { /* Mutation error is displayed below. */ });
  };
  return <div><PageHeader title="Thông báo của tôi" description="Cập nhật từ phòng khám về lịch khám của bạn." />
    {markRead.isError && <p role="alert" className="mb-4 rounded-xl bg-red-50 p-3 text-sm text-red-700">{getApiErrorMessage(markRead.error)}</p>}
    <Card className="p-4 sm:p-5"><AsyncStateView loading={query.isLoading} error={query.error} empty={!query.data?.content.length} emptyTitle="Chưa có thông báo" onRetry={() => void query.refetch()}>
      <ul className="space-y-3">{query.data?.content.map((item) => <li key={item.id} className={`rounded-xl border p-4 ${item.readAt ? "border-slate-200" : "border-primary-200 bg-primary-50/40"}`}>
        <Button variant="ghost" className="h-auto w-full justify-start whitespace-normal text-left" disabled={markRead.isPending} onClick={() => void openNotification(item.id, !item.readAt)}>{!item.readAt && <span className="h-2 w-2 shrink-0 rounded-full bg-primary-700" />}<span>{item.title}</span></Button>
        <p className="mt-1 text-xs text-muted">{formatDateTime(item.createdAt)} · {item.readAt ? "Đã đọc" : "Chưa đọc"}</p>
        {selectedId === item.id && <div className="mt-3 space-y-3"><p className="text-sm leading-relaxed text-ink">{item.content}</p><Link className="inline-block text-sm font-semibold text-primary-700 hover:underline" to={`/patient/appointments/${item.appointmentId}`}>Xem lịch khám liên quan</Link></div>}
      </li>)}</ul>
      {query.data && <div className="mt-5"><Pagination page={query.data.page} totalPages={query.data.totalPages} totalElements={query.data.totalElements} onPageChange={(value) => { setPage(value); setSelectedId(null); }} /></div>}
    </AsyncStateView></Card>
  </div>;
}
