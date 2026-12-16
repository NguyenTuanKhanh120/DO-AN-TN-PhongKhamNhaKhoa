import { CalendarDays, Check, ChevronRight, Clock3, Search, Stethoscope } from "lucide-react";
import { useEffect, useMemo, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { AsyncStateView } from "@/components/common/AsyncStateView";
import { AvailableCasePicker, availableCaseKey } from "@/components/common/AvailableCasePicker";
import { PageHeader } from "@/components/common/PageHeader";
import { ServiceImage } from "@/components/common/ServiceImage";
import { Button } from "@/components/ui/Button";
import { Card } from "@/components/ui/Card";
import { Pagination } from "@/components/ui/Pagination";
import { Input } from "@/components/ui/Input";
import { useDebouncedValue } from "@/hooks/useDebouncedValue";
import { useToast } from "@/contexts/ToastContext";
import { useDoctorCalendar, useServiceDoctors, useServices, useService, useAvailableSlots } from "@/features/public/hooks/usePublicData";
import { ApiError, getApiErrorMessage } from "@/services/api/errors";
import type { AvailableSlot, ScheduleSession } from "@/types/domain";
import { addCalendarDays, clinicToday } from "@/utils/date";
import {
  calendarStatusLabels,
  formatDate,
  formatMoney,
  formatQueueLabel,
  formatSessionWindow,
  formatTime,
} from "@/utils/format";
import { useBookAppointment, usePatientAppointments } from "../hooks/usePatientData";

const activeAppointmentStatuses = new Set(["BOOKED", "CHECKED_IN", "IN_PROGRESS"]);

function readCasePrefill(session: string | null, queueNumber: string | null): {
  session: ScheduleSession;
  queueNumber: number;
} | null {
  const parsedQueue = Number(queueNumber);
  if ((session !== "MORNING" && session !== "AFTERNOON") || (parsedQueue !== 1 && parsedQueue !== 2)) return null;
  return { session, queueNumber: parsedQueue };
}

export default function BookingPage() {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const { showToast } = useToast();
  const queryServiceId = searchParams.get("serviceId") ?? "";
  const queryDoctorId = searchParams.get("doctorId") ?? "";
  const queryDate = searchParams.get("date") ?? "";
  const querySession = searchParams.get("session");
  const queryQueueNumber = searchParams.get("queueNumber");
  const [serviceId, setServiceId] = useState(queryServiceId);
  const [servicePage, setServicePage] = useState(0);
  const [serviceSearch, setServiceSearch] = useState("");
  const [doctorId, setDoctorId] = useState(queryDoctorId);
  const [date, setDate] = useState(queryDate);
  const [selectedCase, setSelectedCase] = useState<AvailableSlot | null>(null);
  const [casePrefill, setCasePrefill] = useState(() => readCasePrefill(querySession, queryQueueNumber));
  const initialSelection = useRef({ serviceId, doctorId, date });

  useEffect(() => {
    initialSelection.current = { serviceId: queryServiceId, doctorId: queryDoctorId, date: queryDate };
    setServiceId(queryServiceId);
    setDoctorId(queryDoctorId);
    setDate(queryDate);
    setSelectedCase(null);
    setCasePrefill(readCasePrefill(querySession, queryQueueNumber));
  }, [queryDate, queryDoctorId, queryQueueNumber, queryServiceId, querySession]);

  const previousAppointmentId = searchParams.get("previousAppointmentId");
  const services = useServices({ active: true, search: useDebouncedValue(serviceSearch.trim()), page: servicePage, size: 6 });
  const serviceDetail = useService(serviceId || undefined);
  const doctors = useServiceDoctors(serviceId || undefined);
  const fromDate = clinicToday();
  const toDate = addCalendarDays(fromDate, 13);
  const calendar = useDoctorCalendar(doctorId || undefined, serviceId || undefined, fromDate, toDate);
  const slots = useAvailableSlots(doctorId || undefined, serviceId || undefined, date || undefined);
  const patientAppointments = usePatientAppointments(
    { fromDate: date || undefined, toDate: date || undefined, page: 0, size: 100 },
    Boolean(date),
  );
  const booking = useBookAppointment();
  const selectedService = serviceDetail.data ?? services.data?.content.find((item) => item.id === serviceId);
  const selectedDoctor = doctors.data?.find((item) => item.id === doctorId);
  const availableDays = useMemo(() => calendar.data?.days ?? [], [calendar.data]);
  const disabledSessions = useMemo(() => {
    const values = patientAppointments.data?.content
      .filter((appointment) => activeAppointmentStatuses.has(appointment.status) && appointment.session)
      .map((appointment) => appointment.session as ScheduleSession) ?? [];
    return [...new Set(values)];
  }, [patientAppointments.data]);

  useEffect(() => {
    const initial = initialSelection.current;
    if (serviceId !== initial.serviceId || doctorId !== initial.doctorId || date !== initial.date) setCasePrefill(null);
  }, [date, doctorId, serviceId]);

  useEffect(() => {
    if (!casePrefill || !slots.isSuccess) return;
    const matched = slots.data.find((item) =>
      item.session === casePrefill.session && item.queueNumber === casePrefill.queueNumber,
    );
    if (matched && !disabledSessions.includes(matched.session)) setSelectedCase(matched);
    setCasePrefill(null);
  }, [casePrefill, disabledSessions, slots.data, slots.isSuccess]);

  useEffect(() => {
    if (!selectedCase) return;
    const stillAvailable = slots.data?.some((item) => availableCaseKey(item) === availableCaseKey(selectedCase));
    if (!stillAvailable || disabledSessions.includes(selectedCase.session)) setSelectedCase(null);
  }, [disabledSessions, selectedCase, slots.data]);

  const submit = async () => {
    if (!serviceId || !doctorId || !selectedCase) return;
    try {
      const result = await booking.mutateAsync({
        serviceId,
        doctorId,
        appointmentDate: selectedCase.date,
        session: selectedCase.session,
        queueNumber: selectedCase.queueNumber,
        previousAppointmentId,
      });
      showToast("Đặt lịch khám thành công", "success");
      navigate(`/patient/appointments/${result.id}`);
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) {
        showToast(error.message, "error");
        setSelectedCase(null);
        await Promise.all([slots.refetch(), calendar.refetch(), patientAppointments.refetch()]);
      } else showToast(getApiErrorMessage(error), "error");
    }
  };

  const resetAfterService = () => { setDoctorId(""); setDate(""); setSelectedCase(null); };
  const resetAfterDoctor = () => { setDate(""); setSelectedCase(null); setCasePrefill(null); };

  return (
    <div>
      <PageHeader title={previousAppointmentId ? "Đặt lịch tái khám" : "Đặt lịch khám"} description="Chọn dịch vụ, bác sĩ, ngày, buổi và ca khám phù hợp." />
      <div className="mb-6 flex flex-wrap items-center gap-2 text-xs font-semibold text-slate-500">
        {["Dịch vụ", "Bác sĩ", "Ngày khám", "Buổi & ca", "Xác nhận"].map((label, index) => (
          <span key={label} className="flex items-center gap-2">
            <span className={`grid h-7 w-7 place-items-center rounded-full ${[Boolean(serviceId), Boolean(doctorId), Boolean(date), Boolean(selectedCase), false][index] ? "bg-primary-700 text-white" : "bg-slate-200 text-slate-600"}`}>{index + 1}</span>
            {label}{index < 4 && <ChevronRight className="h-4 w-4" />}
          </span>
        ))}
      </div>
      <div className="space-y-6">
        <Card className="p-5">
          <h2 className="mb-4 flex items-center gap-2 font-bold"><Stethoscope className="h-5 w-5 text-primary-700" /> 1. Chọn dịch vụ</h2>
          <div className="mb-4 sm:max-w-md">
            <Input
              value={serviceSearch}
              onChange={(event) => {
                setServiceSearch(event.target.value);
                setServicePage(0);
              }}
              placeholder="Tìm dịch vụ"
              aria-label="Tìm dịch vụ"
              icon={<Search className="h-4 w-4" />}
            />
          </div>
          <AsyncStateView loading={services.isLoading} error={services.error} empty={!services.data?.content.length} onRetry={() => void services.refetch()} emptyTitle="Không tìm thấy dịch vụ" emptyDescription="Hãy thử tìm bằng từ khóa khác.">
            <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
              {services.data?.content.map((item) => (
                <button key={item.id} type="button" onClick={() => { setServiceId(item.id); resetAfterService(); }} className={`overflow-hidden rounded-xl border text-left transition ${serviceId === item.id ? "border-primary-600 bg-primary-50 ring-2 ring-primary-100" : "border-slate-200 hover:border-primary-300"}`}>
                  <ServiceImage src={item.imageUrl} alt={item.name} className="h-28 w-full" />
                  <span className="block p-4"><span className="flex items-start justify-between gap-2"><span className="font-semibold text-ink">{item.name}</span>{serviceId === item.id && <Check className="h-5 w-5 shrink-0 text-primary-700" />}</span><span className="mt-2 block text-sm font-bold text-primary-700">{formatMoney(item.price)}</span></span>
                </button>
              ))}
            </div>
            {services.data && (
              <div className="mt-5">
                <Pagination
                  showNumbers
                  page={services.data.page}
                  totalPages={services.data.totalPages}
                  totalElements={services.data.totalElements}
                  onPageChange={setServicePage}
                />
              </div>
            )}
          </AsyncStateView>
        </Card>

        {serviceId && <Card className="p-5">
          <h2 className="mb-4 flex items-center gap-2 font-bold"><Stethoscope className="h-5 w-5 text-primary-700" /> 2. Chọn bác sĩ</h2>
          <AsyncStateView loading={doctors.isLoading} error={doctors.error} empty={!doctors.data?.length}>
            <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
              {doctors.data?.map((doctor) => (
                <button key={doctor.id} type="button" disabled={doctor.workingStatus !== "ACTIVE"} onClick={() => { setDoctorId(doctor.id); resetAfterDoctor(); }} className={`rounded-xl border p-4 text-left transition disabled:opacity-50 ${doctorId === doctor.id ? "border-primary-600 bg-primary-50 ring-2 ring-primary-100" : "border-slate-200 hover:border-primary-300"}`}>
                  <span className="font-semibold text-ink">{doctor.fullName}</span><span className="mt-1 block text-sm text-muted">{doctor.specialization}</span>
                </button>
              ))}
            </div>
          </AsyncStateView>
        </Card>}

        {doctorId && <Card className="p-5">
          <h2 className="mb-4 flex items-center gap-2 font-bold"><CalendarDays className="h-5 w-5 text-primary-700" /> 3. Chọn ngày khám</h2>
          <AsyncStateView loading={calendar.isLoading} error={calendar.error} empty={!availableDays.length}>
            <div className="grid grid-cols-2 gap-2 sm:grid-cols-4 lg:grid-cols-7">
              {availableDays.map((day) => (
                <button key={day.date} type="button" disabled={day.status !== "AVAILABLE"} onClick={() => { setDate(day.date); setSelectedCase(null); setCasePrefill(null); }} className={`rounded-xl border p-3 text-center text-sm transition disabled:cursor-not-allowed disabled:bg-slate-50 disabled:text-slate-400 ${date === day.date ? "border-primary-600 bg-primary-50 ring-2 ring-primary-100" : "border-slate-200"}`}>
                  <span className="block font-bold">{formatDate(day.date)}</span><span className="mt-1 block text-[11px]">{calendarStatusLabels[day.status]}</span>
                </button>
              ))}
            </div>
          </AsyncStateView>
        </Card>}

        {date && <Card className="p-5">
          <h2 className="mb-4 flex items-center gap-2 font-bold"><Clock3 className="h-5 w-5 text-primary-700" /> 4. Chọn buổi và ca khám</h2>
          {calendar.data?.days.find((day) => day.date === date)?.sessions?.filter((session) => session.status === "ABSENT").map((session) => <p key={session.session} className="mb-3 rounded-xl bg-amber-50 p-3 text-sm text-amber-900">{session.session === "MORNING" ? "Buổi sáng" : "Buổi chiều"}: bác sĩ vắng, không nhận đăng ký. Vui lòng chọn buổi hoặc ngày khác.</p>)}
          <AsyncStateView loading={slots.isLoading} error={slots.error} empty={!slots.data?.length} emptyTitle="Ngày này không còn ca khám hợp lệ">
            <AvailableCasePicker slots={slots.data ?? []} selected={selectedCase} onSelect={setSelectedCase} disabledSessions={disabledSessions} />
          </AsyncStateView>
        </Card>}

        {selectedCase && <Card className="border-primary-100 bg-primary-50/40 p-5">
          <h2 className="font-bold text-ink">5. Xác nhận lịch khám</h2>
          <dl className="mt-4 grid gap-3 text-sm sm:grid-cols-2">
            <div><dt className="text-muted">Dịch vụ</dt><dd className="font-semibold">{selectedService?.name}</dd></div>
            <div><dt className="text-muted">Bác sĩ</dt><dd className="font-semibold">{selectedDoctor?.fullName}</dd></div>
            <div><dt className="text-muted">Ngày khám</dt><dd className="font-semibold">{formatDate(selectedCase.date)}</dd></div>
            <div><dt className="text-muted">Buổi khám</dt><dd className="font-semibold">{formatSessionWindow(selectedCase.session, selectedCase.sessionStartTime, selectedCase.sessionEndTime)}</dd></div>
            <div><dt className="text-muted">Ca khám</dt><dd className="font-semibold">{formatQueueLabel(selectedCase.queueNumber)} · dự kiến {formatTime(selectedCase.estimatedStartTime)}</dd></div>
            <div><dt className="text-muted">Loại lịch</dt><dd className="font-semibold">{previousAppointmentId ? "Tái khám" : "Khám thông thường"}</dd></div>
          </dl>
          <div className="mt-5 flex justify-start"><Button size="lg" onClick={() => void submit()} loading={booking.isPending}><Check className="h-5 w-5" /> Xác nhận đặt lịch</Button></div>
        </Card>}
      </div>
    </div>
  );
}
