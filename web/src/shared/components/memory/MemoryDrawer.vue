<template>
  <Transition name="mask">
    <div v-if="visible" class="drawer-mask" @click="$emit('close')" />
  </Transition>
  <Transition name="drawer">
    <div v-if="visible" class="drawer">
      <div class="drawer-header">
        <div class="drawer-title"><span class="section-icon-title"><Library :size="18"/></span><span>我的 AI 记忆</span></div>
        <button class="close-btn" @click="$emit('close')"><X :size="18"/></button>
      </div>
      <div class="drawer-body">
        <section class="section">
          <div class="section-header">
            <UserCircle :size="15" class="section-icon"/>
            <span class="section-title">基础画像</span>
            <button class="edit-btn" @click="editingProfile=!editingProfile">
              <Pencil :size="12"/> {{ editingProfile ? '收起' : '编辑' }}
            </button>
          </div>
          <div v-if="!editingProfile" class="profile-tags">
            <template v-if="hasProfile">
              <div v-if="profile.role" class="tag-row"><span class="tag-label">职业</span><span class="tag-val">{{profile.role}}</span></div>
              <div v-if="profile.budgetLevel" class="tag-row"><span class="tag-label">预算</span><span :class="['tag-val','budget',profile.budgetLevel.toLowerCase()]">{{budgetText(profile.budgetLevel)}}</span></div>
              <div v-if="profile.city" class="tag-row"><span class="tag-label">城市</span><span class="tag-val">{{profile.city}}</span></div>
              <div v-if="profile.foodRestrictions?.length" class="tag-row">
                <span class="tag-label">忌口</span>
                <div class="tag-chips"><span v-for="f in profile.foodRestrictions" :key="f" class="chip chip-red">{{f}}</span></div>
              </div>
              <div v-if="profile.interests?.length" class="tag-row">
                <span class="tag-label">偏好</span>
                <div class="tag-chips"><span v-for="t in profile.interests" :key="t" class="chip chip-blue">{{t}}</span></div>
              </div>
              <div v-if="profile.notes" class="tag-row"><span class="tag-label">备注</span><span class="tag-val notes">{{profile.notes}}</span></div>
            </template>
            <div v-else class="empty-hint">暂无画像，点击编辑完善你的专属标签</div>
          </div>
          <div v-else class="profile-form">
            <label>职业 / 身份<input v-model="editForm.role" placeholder="程序员、学生、自由职业者"/></label>
            <label>预算等级
              <select v-model="editForm.budgetLevel">
                <option value="">不限</option>
                <option value="LOW">低（L）</option>
                <option value="MEDIUM">中（M）</option>
                <option value="HIGH">高（H）</option>
              </select>
            </label>
            <label>所在城市<input v-model="editForm.city" placeholder="北京、上海"/></label>
            <label>饮食忌口<input v-model="editForm.foodRestrictionsRaw" placeholder="香菜, 花生"/></label>
            <label>兴趣偏好<input v-model="editForm.interestsRaw" placeholder="科技, 旅行"/></label>
            <label>备注<input v-model="editForm.notes" placeholder="其他补充信息"/></label>
            <div class="form-actions"><button class="btn-save" :disabled="saving" @click="saveProfile">{{saving?'保存中...':'保存画像'}}</button></div>
          </div>
        </section>
        <section class="section">
          <div class="section-header">
            <BookOpen :size="15" class="section-icon"/>
            <span class="section-title">AI 语义记忆</span>
            <span class="mem-count">{{memories.length}} 条</span>
          </div>
          <div v-if="loading" class="loading-row"><Loader2 :size="16" class="spin"/> 加载中...</div>
          <div v-else-if="memories.length===0" class="empty-hint">还没有 AI 记忆，跟 Agent 多聊聊就会自动生成</div>
          <div v-else class="mem-list">
            <div v-for="mem in memories" :key="mem.id" class="mem-card"
              @mouseenter="hoverId=mem.id" @mouseleave="hoverId=null">
              <div class="mem-content">{{mem.content}}</div>
              <div class="mem-meta">{{formatTime(mem.timestamp)}}</div>
              <Transition name="del-btn">
                <button v-if="hoverId===mem.id" class="mem-del" @click.stop="forgetMemory(mem.id)"><Trash2 :size="13"/></button>
              </Transition>
            </div>
          </div>
        </section>
      </div>
      <div class="drawer-footer">
        <div class="correct-bar">
          <input v-model="newFact" class="fact-input" placeholder="告诉 AI 一个新事实" @keydown.enter.prevent="submitCorrection"/>
          <button class="correct-btn" :disabled="!newFact.trim()||correcting" @click="submitCorrection">
            <Plus :size="14"/> {{correcting?'纠正中...':'纠正'}}
          </button>
        </div>
      </div>
    </div>
  </Transition>
</template>

<script setup>
import { ref, watch, computed } from 'vue'
import { X, UserCircle, Library, BookOpen, Pencil, Trash2, Plus, Loader2 } from 'lucide-vue-next'
import { getPersona, updateBasicProfile, deleteMemory, correctMemory } from '@/api'

const props = defineProps({ visible: { type: Boolean, default: false } })
const emit = defineEmits(['close'])

const loading = ref(false)
const saving = ref(false)
const correcting = ref(false)
const hoverId = ref(null)
const editingProfile = ref(false)
const newFact = ref('')
const profile = ref({})
const memories = ref([])
const editForm = ref({ role:'', budgetLevel:'', city:'', foodRestrictionsRaw:'', interestsRaw:'', notes:'' })

const hasProfile = computed(() => {
  const p = profile.value
  return p.role || p.budgetLevel || p.city || p.foodRestrictions?.length || p.interests?.length || p.notes
})
const budgetText = (l) => ({ LOW:'低预算', MEDIUM:'中等预算', HIGH:'高预算' }[l] || l)
const formatTime = (ts) => {
  if (!ts) return ''
  return new Date(Number(ts)).toLocaleString('zh-CN', { month:'2-digit', day:'2-digit', hour:'2-digit', minute:'2-digit' })
}

const loadData = async () => {
  loading.value = true
  try {
    const res = await getPersona()
    const data = res.data || {}
    profile.value = data.basicInfo || {}
    memories.value = (data.aiMemories || []).sort((a,b) => b.timestamp - a.timestamp)
    const p = profile.value
    editForm.value = {
      role: p.role||'', budgetLevel: p.budgetLevel||'', city: p.city||'',
      foodRestrictionsRaw: (p.foodRestrictions||[]).join(', '),
      interestsRaw: (p.interests||[]).join(', '), notes: p.notes||''
    }
  } catch(e) { console.warn('[MemoryDrawer] load failed', e); alert(e?.message || '加载记忆失败，请稍后重试') }
  finally { loading.value = false }
}

watch(() => props.visible, (v) => { if (v) loadData(); else editingProfile.value = false })

const saveProfile = async () => {
  saving.value = true
  try {
    const payload = {
      role: editForm.value.role||null, budgetLevel: editForm.value.budgetLevel||null,
      city: editForm.value.city||null,
      foodRestrictions: editForm.value.foodRestrictionsRaw ? editForm.value.foodRestrictionsRaw.split(',').map(s => s.trim()).filter(Boolean) : null,
      interests: editForm.value.interestsRaw ? editForm.value.interestsRaw.split(',').map(s => s.trim()).filter(Boolean) : null,
      notes: editForm.value.notes||null
    }
    const res = await updateBasicProfile(payload)
    profile.value = res.data || profile.value
    editingProfile.value = false
  } catch(e) { console.warn('[MemoryDrawer] save failed', e); alert(e?.message || '保存画像失败，请稍后重试') }
  finally { saving.value = false }
}

const forgetMemory = async (id) => {
  try { await deleteMemory(id); memories.value = memories.value.filter(m => m.id !== id) }
  catch(e) { console.warn('[MemoryDrawer] delete failed', e); alert(e?.message || '删除记忆失败，请稍后重试') }
}

const submitCorrection = async () => {
  if (!newFact.value.trim()) return
  correcting.value = true
  try {
    await correctMemory(newFact.value.trim())
    newFact.value = ''
    setTimeout(loadData, 800)
  } catch(e) { console.warn('[MemoryDrawer] correct failed', e); alert(e?.message || '纠正记忆失败，请稍后重试') }
  finally { correcting.value = false }
}
</script>

<style scoped>
.drawer-mask{position:fixed;inset:0;background:rgba(0,0,0,.32);backdrop-filter:blur(2px);z-index:200}
.mask-enter-active,.mask-leave-active{transition:opacity .28s}
.mask-enter-from,.mask-leave-to{opacity:0}
.drawer{position:fixed;top:0;right:0;bottom:0;width:420px;max-width:96vw;background:rgba(255,255,255,.97);backdrop-filter:blur(20px);box-shadow:-8px 0 40px rgba(0,0,0,.12);z-index:201;display:flex;flex-direction:column;border-left:1px solid rgba(0,0,0,.07)}
.drawer-enter-active,.drawer-leave-active{transition:transform .3s cubic-bezier(.4,0,.2,1)}
.drawer-enter-from,.drawer-leave-to{transform:translateX(100%)}
.drawer-header{display:flex;align-items:center;justify-content:space-between;padding:18px 20px 14px;border-bottom:1px solid rgba(0,0,0,.06);flex-shrink:0}
.drawer-title{display:flex;align-items:center;gap:8px;font-size:16px;font-weight:600;color:#1f1f1f}
.section-icon-title{color:#8c4fff;display:flex;align-items:center}
.close-btn{width:32px;height:32px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:#5f6368;background:none;border:none;cursor:pointer;transition:background .15s}
.close-btn:hover{background:#f0f4f9}
.drawer-body{flex:1;overflow-y:auto;padding:20px 20px 8px;display:flex;flex-direction:column;gap:24px}
.drawer-body::-webkit-scrollbar{width:5px}
.drawer-body::-webkit-scrollbar-thumb{background:#d0d7e5;border-radius:999px}
.section{display:flex;flex-direction:column;gap:12px}
.section-header{display:flex;align-items:center;gap:6px;padding-bottom:8px;border-bottom:1px solid rgba(0,0,0,.06)}
.section-icon{color:#8c4fff;flex-shrink:0}
.section-title{font-size:12px;font-weight:700;color:#3c4043;flex:1;letter-spacing:.5px;text-transform:uppercase}
.mem-count{font-size:11px;color:#9aa0a6;background:#f0f4f9;padding:2px 8px;border-radius:10px}
.edit-btn{display:flex;align-items:center;gap:4px;font-size:12px;color:#1a73e8;background:none;border:none;cursor:pointer;padding:3px 8px;border-radius:6px;transition:background .12s}
.edit-btn:hover{background:#e8f0fe}
.profile-tags{display:flex;flex-direction:column;gap:8px}
.tag-row{display:flex;align-items:flex-start;gap:10px}
.tag-label{flex-shrink:0;min-width:36px;font-size:11px;font-weight:600;color:#9aa0a6;padding-top:3px;letter-spacing:.3px}
.tag-val{font-size:13.5px;color:#3c4043;line-height:1.5}
.tag-val.notes{color:#5f6368;font-style:italic}
.tag-chips{display:flex;flex-wrap:wrap;gap:5px}
.chip{padding:2px 10px;border-radius:12px;font-size:12px;font-weight:500}
.chip-red{background:#fce8e6;color:#c5221f}
.chip-blue{background:#e8f0fe;color:#1a73e8}
.budget.low{color:#2d7d32;background:#e6f4ea;padding:2px 10px;border-radius:12px;font-size:12px;font-weight:500}
.budget.medium{color:#e37400;background:#fef7e0;padding:2px 10px;border-radius:12px;font-size:12px;font-weight:500}
.budget.high{color:#c5221f;background:#fce8e6;padding:2px 10px;border-radius:12px;font-size:12px;font-weight:500}
.empty-hint{font-size:13px;color:#9aa0a6;text-align:center;padding:16px 0;line-height:1.6}
.profile-form{display:flex;flex-direction:column;gap:10px}
.profile-form label{display:flex;flex-direction:column;gap:5px;font-size:12px;font-weight:600;color:#5f6368}
.profile-form input,.profile-form select{padding:8px 12px;border:1px solid #e0e4ea;border-radius:8px;font-size:13.5px;color:#1f1f1f;outline:none;transition:border-color .15s;background:#fff}
.profile-form input:focus,.profile-form select:focus{border-color:#8c4fff}
.form-actions{margin-top:4px}
.btn-save{padding:9px 24px;background:linear-gradient(135deg,#8c4fff,#0085ff);color:#fff;border:none;border-radius:10px;font-size:13px;font-weight:600;cursor:pointer;transition:opacity .15s}
.btn-save:hover{opacity:.88}
.btn-save:disabled{opacity:.5;cursor:not-allowed}
.loading-row{display:flex;align-items:center;gap:8px;font-size:13px;color:#9aa0a6;padding:12px 0}
.spin{animation:spin 1s linear infinite}
@keyframes spin{to{transform:rotate(360deg)}}
.mem-list{display:flex;flex-direction:column;gap:8px}
.mem-card{position:relative;padding:12px 14px;background:#f8faff;border:1px solid #e8f0ff;border-radius:12px;transition:box-shadow .15s,border-color .15s}
.mem-card:hover{box-shadow:0 2px 12px rgba(140,79,255,.1);border-color:#c5d8ff}
.mem-content{font-size:13.5px;color:#444;line-height:1.65;padding-right:24px}
.mem-meta{font-size:11px;color:#b0b7c3;margin-top:4px}
.mem-del{position:absolute;top:8px;right:8px;width:26px;height:26px;border-radius:50%;display:flex;align-items:center;justify-content:center;background:#fff0f0;color:#e53935;border:none;cursor:pointer;transition:background .15s}
.mem-del:hover{background:#ffcdd2}
.del-btn-enter-active,.del-btn-leave-active{transition:opacity .18s,transform .18s}
.del-btn-enter-from,.del-btn-leave-to{opacity:0;transform:scale(.7)}
.drawer-footer{padding:14px 20px;border-top:1px solid rgba(0,0,0,.07);flex-shrink:0;background:rgba(255,255,255,.98)}
.correct-bar{display:flex;gap:8px;align-items:center}
.fact-input{flex:1;padding:9px 14px;border:1px solid #e0e4ea;border-radius:10px;font-size:13px;outline:none;transition:border-color .15s;color:#1f1f1f}
.fact-input:focus{border-color:#8c4fff}
.correct-btn{display:flex;align-items:center;gap:5px;padding:9px 16px;background:linear-gradient(135deg,#8c4fff,#0085ff);color:#fff;border:none;border-radius:10px;font-size:13px;font-weight:600;cursor:pointer;white-space:nowrap;transition:opacity .15s;flex-shrink:0}
.correct-btn:hover{opacity:.88}
.correct-btn:disabled{opacity:.45;cursor:not-allowed}
</style>