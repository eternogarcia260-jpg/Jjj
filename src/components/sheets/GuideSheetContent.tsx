import {
  DEVICE_ACTION_METADATA,
  defaultActionFor,
  GESTURE_METADATA,
  type GestureType,
  MINIMALIST_ACTIVE_GESTURES,
} from '../../model/gestureModels';
import { GestureIcon } from '../GestureIcon';

export function GuideScreenContent({ lastGesture }: { lastGesture: GestureType | null }) {
  return (
    <div className="flex flex-col gap-4">
      {/* 5 Gestos principales */}
      <section data-testid="gesture_guide_card" className="flex flex-col gap-2.5">
        <div className="flex items-center justify-between gap-2">
          <h3 className="text-[13px] leading-[18px] font-semibold text-[#F5F5F7]">
            Gestos rápidos
          </h3>
          <span className="text-[11px] leading-[15px] text-[#A8A6A0]">
            Palma abierta = reposo seguro
          </span>
        </div>

        <div className="grid grid-cols-1 min-[680px]:grid-cols-2 gap-2.5">
          {MINIMALIST_ACTIVE_GESTURES.map((gesture) => {
            const meta = GESTURE_METADATA[gesture];
            const action = DEVICE_ACTION_METADATA[defaultActionFor(gesture)];
            const isLast = lastGesture === gesture;

            return (
              <div
                key={gesture}
                data-testid={`gesture_guide_row_${gesture.toLowerCase()}`}
                className={`rounded-[16px] px-3.5 py-2.5 flex items-center gap-3 border transition-colors ${
                  isLast ? 'bg-[#30D158]/10 border-[#30D158]/40' : 'liquid-glass-subcard'
                }`}
              >
                <div
                  className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
                    isLast
                      ? 'bg-[#30D158]/18 border-[#30D158]/45'
                      : 'bg-white/[0.06] border-white/[0.14]'
                  }`}
                >
                  <GestureIcon
                    gesture={gesture}
                    className={`w-[18px] h-[18px] ${
                      isLast ? 'text-[#30D158]' : 'text-[#E8E6E0]'
                    }`}
                  />
                </div>
                <div className="flex-1 min-w-0">
                  <p className="text-[13px] leading-[18px] font-semibold text-[#F5F5F7]">
                    {action.displayName}
                  </p>
                  <p className="text-[11px] leading-[15px] text-[#A8A6A0]">
                    {meta.description}
                  </p>
                </div>
                {isLast && (
                  <span className="px-2.5 py-0.5 rounded-full bg-[#30D158]/15 border border-[#30D158]/35 text-[#9FF5B4] font-mono-hud text-[10px] font-medium shrink-0 whitespace-nowrap">
                    Activo
                  </span>
                )}
              </div>
            );
          })}
        </div>
      </section>

      {/* Puntero con el índice */}
      <section data-testid="wand_guide_card" className="flex flex-col gap-2">
        <div className="flex items-center justify-between gap-2">
          <h3 className="text-[13px] leading-[18px] font-semibold text-[#F5F5F7]">
            Puntero con el índice
          </h3>
          <span className="text-[11px] leading-[15px] text-[#A8A6A0]">
            En Automático o Solo puntero
          </span>
        </div>

        <div className="grid grid-cols-3 gap-1.5">
          <WandMicroHint title="1 dedo" detail="Mueve el puntero" />
          <WandMicroHint title="2 dedos" detail="Clic rápido" />
          <WandMicroHint title="Palma abierta" detail="Ancla el cursor: scroll y ← →" />
        </div>
      </section>

      {/* Control por voz offline (Vosk) */}
      <section data-testid="voice_guide_card" className="flex flex-col gap-2">
        <div className="flex items-center justify-between gap-2">
          <h3 className="text-[13px] leading-[18px] font-semibold text-[#F5F5F7]">
            Control por voz offline (Vosk)
          </h3>
          <span className="text-[11px] leading-[15px] text-[#A8A6A0]">
            Simultáneo a los gestos
          </span>
        </div>
        <div className="rounded-[18px] liquid-glass-subcard px-3.5 py-2.5 flex flex-col divide-y divide-white/[0.08]">
          <ModeGuideRow
            title="Abrir paneles y apps"
            detail="Di «gesto abre Controles», «abre Guía», «abre Autorización» o en la app Android «gesto abre YouTube / Spotify»."
          />
          <ModeGuideRow
            title="Navegación y multimedia"
            detail="Di «ir atrás», «bajar página», «subir página», «pasar página», «pausar vídeo», «siguiente canción» o «subir volumen»."
          />
          <ModeGuideRow
            title="Protección frente a vídeos"
            detail="En «Protegido en altavoz», si hay audio sonando sin auriculares, exige decir «gesto» antes del comando para evitar disparos por vídeos."
          />
        </div>
      </section>

      {/* Modos */}
      <section data-testid="modes_guide_card" className="flex flex-col gap-2">
        <h3 className="text-[13px] leading-[18px] font-semibold text-[#F5F5F7]">
          Modos
        </h3>
        <div className="rounded-[18px] liquid-glass-subcard px-3.5 py-2.5 flex flex-col divide-y divide-white/[0.08]">
          <ModeGuideRow
            title="Automático"
            detail="Usa los 5 gestos; apunta con el índice para usar el puntero (palma abierta para anclar el cursor y desplazarte) y vuelve tras 1 s sin apuntar o al cerrar el puño."
          />
          <ModeGuideRow
            title="Solo puntero"
            detail="Mantiene el puntero activo siempre que vea tu mano y pausa los 5 gestos."
          />
          <ModeGuideRow
            title="Solo gestos"
            detail="Usa únicamente los 5 gestos rápidos sin mostrar puntero."
          />
          <ModeGuideRow
            title="Usar fuera de la app"
            detail="Mantiene el control activo en ventana flotante al cambiar de pestaña."
          />
        </div>
      </section>
    </div>
  );
}

function ModeGuideRow({ title, detail }: { title: string; detail: string }) {
  return (
    <div className="py-2 first:pt-1 last:pb-1 flex flex-col gap-0.5">
      <p className="text-[12px] leading-[16px] font-semibold text-[#F5F5F7]">{title}</p>
      <p className="text-[11px] leading-[15px] text-[#A8A6A0]">{detail}</p>
    </div>
  );
}

function WandMicroHint({ title, detail }: { title: string; detail: string }) {
  return (
    <div className="rounded-[12px] liquid-glass-subcard px-2 py-2 min-w-0">
      <p className="text-[11px] leading-[14px] font-semibold text-[#F5F5F7]">{title}</p>
      <p className="text-[10px] leading-[13px] text-[#A8A6A0] mt-0.5">{detail}</p>
    </div>
  );
}
