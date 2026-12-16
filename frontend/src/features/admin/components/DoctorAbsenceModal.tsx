import { zodResolver } from "@hookform/resolvers/zod";
import { useState } from "react";
import { useForm } from "react-hook-form";
import { AsyncStateView } from "@/components/common/AsyncStateView";
import { Button } from "@/components/ui/Button";
import { FormField } from "@/components/ui/FormField";
import { Input } from "@/components/ui/Input";
import { Modal } from "@/components/ui/Modal";
import { Select } from "@/components/ui/Select";
import { Textarea } from "@/components/ui/Textarea";
import { useToast } from "@/contexts/ToastContext";
import { useDoctors } from "@/features/public/hooks/usePublicData";
import { useDebouncedValue } from "@/hooks/useDebouncedValue";
import { getApiErrorMessage } from "@/services/api/errors";
import { clinicToday } from "@/utils/date";
import { useAnnounceDoctorAbsence, usePreviewDoctorAbsence } from "../hooks/useAdminData";
import type { DoctorAbsencePayload, DoctorAbsencePreview } from "../services/admin-service";
import { doctorAbsenceSchema, type DoctorAbsenceFormValues } from "../utils/validation";

export function DoctorAbsenceModal({ onClose }: { onClose: () => void }) {
  const [search, setSearch] = useState("");
  const doctors = useDoctors({ search: useDebouncedValue(search), size: 100 });
  const preview = usePreviewDoctorAbsence();
  const announce = useAnnounceDoctorAbsence();
  const { showToast } = useToast();
  const [review, setReview] = useState<{ payload: DoctorAbsencePayload; result: DoctorAbsencePreview } | null>(null);
  const form = useForm<DoctorAbsenceFormValues>({
    resolver: zodResolver(doctorAbsenceSchema),
    defaultValues: { doctorId: "", absenceDate: clinicToday(), period: "MORNING", reason: "" },
  });
  const submit = form.handleSubmit(async (values) => {
    const payload: DoctorAbsencePayload = {
      doctorId: values.doctorId, absenceDate: values.absenceDate, reason: values.reason,
      sessions: values.period === "ALL_DAY" ? ["MORNING", "AFTERNOON"] : [values.period],
    };
    try {
      const result = await preview.mutateAsync(payload);
      setReview({ payload, result });
    } catch (error) {
      form.setError("root", { message: getApiErrorMessage(error) });
    }
  });
  const confirm = async () => {
    if (!review) return;
    try {
      const result = await announce.mutateAsync(review.payload);
      showToast(`Đã báo bác sĩ vắng, khóa buổi khám và tạo ${result.notificationCount} thông báo cho ${result.recipientCount} tài khoản.`, "success");
      onClose();
    } catch (error) {
      form.setError("root", { message: getApiErrorMessage(error) });
    }
  };
  return <Modal open onClose={() => { if (!announce.isPending && !preview.isPending) onClose(); }} title="Báo bác sĩ vắng" className="max-w-2xl">
    {form.formState.errors.root?.message && <p role="alert" className="mb-4 rounded-xl bg-red-50 p-3 text-sm text-red-700">{form.formState.errors.root.message}</p>}
    {review ? <div className="space-y-4">
      <p className="font-semibold">{review.result.doctorName} · {review.result.absenceDate.split("-").reverse().join("/")} · {review.result.sessions.length === 2 ? "Cả ngày" : review.result.sessions[0] === "MORNING" ? "Buổi sáng" : "Buổi chiều"}</p>
      <div className="rounded-xl bg-amber-50 p-4 text-sm text-amber-900"><p className="mb-2 font-bold">Nội dung gửi bệnh nhân</p><p>{review.result.content}</p></div>
      <p className="text-sm">Có <strong>{review.result.appointments.length}</strong> lịch hẹn bị ảnh hưởng; <strong>{review.result.recipientCount}</strong> tài khoản sẽ nhận <strong>{review.result.notificationCount}</strong> thông báo.</p>
      {review.result.appointments.length ? <ul className="max-h-56 space-y-2 overflow-y-auto rounded-xl border border-slate-200 p-3 text-sm">{review.result.appointments.map((item) => <li key={item.id}>
        <span className="font-semibold">{item.patientName}</span> · {item.session === "MORNING" ? "Sáng" : "Chiều"} · Ca {item.queueNumber}
        {!item.hasAccount && <span className="block text-amber-800">Chưa có tài khoản — cần liên hệ trực tiếp.</span>}
      </li>)}</ul> : <p className="text-sm text-muted">Chưa có lịch hẹn bị ảnh hưởng. Buổi đã chọn vẫn sẽ được khóa đăng ký.</p>}
      <p className="text-sm text-muted">Lịch cũ được giữ nguyên và hiển thị cảnh báo bác sĩ vắng. Danh sách sẽ được kiểm tra lại khi xác nhận.</p>
      <div className="flex flex-wrap justify-end gap-3"><Button variant="outline" disabled={announce.isPending} onClick={() => { setReview(null); form.clearErrors("root"); }}>Điều chỉnh</Button><Button loading={announce.isPending} onClick={() => void confirm()}>Xác nhận vắng và gửi thông báo</Button></div>
    </div> : <form onSubmit={submit} className="space-y-4">
      <Input placeholder="Tìm bác sĩ theo tên hoặc chuyên khoa" aria-label="Tìm bác sĩ" value={search} onChange={(event) => setSearch(event.target.value)} />
      <AsyncStateView loading={doctors.isLoading} error={doctors.error} empty={!doctors.data?.content.length} onRetry={() => void doctors.refetch()} emptyTitle="Không tìm thấy bác sĩ">
        <FormField label="Bác sĩ" required error={form.formState.errors.doctorId?.message}><Select {...form.register("doctorId")}><option value="">Chọn bác sĩ</option>{doctors.data?.content.map((doctor) => <option key={doctor.id} value={doctor.id}>{doctor.fullName} — {doctor.specialization}</option>)}</Select></FormField>
      </AsyncStateView>
      <div className="grid gap-4 sm:grid-cols-2">
        <FormField label="Ngày vắng" required error={form.formState.errors.absenceDate?.message}><Input type="date" min={clinicToday()} {...form.register("absenceDate")} /></FormField>
        <FormField label="Buổi vắng" required error={form.formState.errors.period?.message}><Select {...form.register("period")}><option value="MORNING">Buổi sáng</option><option value="AFTERNOON">Buổi chiều</option><option value="ALL_DAY">Cả ngày</option></Select></FormField>
      </div>
      <FormField label="Lý do vắng gửi đến bệnh nhân" required error={form.formState.errors.reason?.message} hint="Lý do sẽ được ghép vào lời xin lỗi và hướng dẫn liên hệ phòng khám."><Textarea maxLength={1000} {...form.register("reason")} /></FormField>
      <div className="flex justify-end gap-3"><Button variant="outline" disabled={preview.isPending} onClick={onClose}>Đóng</Button><Button type="submit" loading={preview.isPending} disabled={!doctors.data?.content.length}>Xem trước thông báo</Button></div>
    </form>}
  </Modal>;
}
