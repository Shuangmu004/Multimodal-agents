/**
 * 首页 / 快捷能力：与侧栏一致的 Lucide 线框图标（按 iconKey 映射）
 */
import {
  Flame,
  FileText,
  Clock,
  CloudSun,
  MapPin,
  Route,
  Languages,
  ListOrdered,
  Lightbulb,
  Code,
  Image,
  Plane,
  Film,
  Scale
} from 'lucide-vue-next'

export const QUICK_ICON_MAP = {
  flame: Flame,
  'file-text': FileText,
  clock: Clock,
  'cloud-sun': CloudSun,
  'map-pin': MapPin,
  route: Route,
  languages: Languages,
  'list-ordered': ListOrdered,
  lightbulb: Lightbulb,
  code: Code,
  image: Image,
  plane: Plane,
  film: Film,
  scale: Scale
}

export function getQuickIconComponent(iconKey) {
  if (!iconKey || !QUICK_ICON_MAP[iconKey]) return null
  return QUICK_ICON_MAP[iconKey]
}
