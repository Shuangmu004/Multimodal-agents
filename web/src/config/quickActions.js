/**
 * 首页与超级智能体空态：label 为展示短名，text 为发给后端的完整句。
 * iconKey 见 quickActionIcons.js（与侧栏同为 Lucide 线框风格）
 */
export const QUICK_CHIPS = [
  { iconKey: 'flame', label: '今日热点', text: '搜索今日热点新闻' },
  { iconKey: 'file-text', label: '研究型长文', text: '请基于网络检索，整理「中山大学校史、学科与科研特色」研究型长文，含背景、教学科研、社会贡献、参考来源，分章节叙述。' },
  { iconKey: 'clock', label: '时间日期', text: '现在是什么时间，今天是周几、农历？' },
  { iconKey: 'cloud-sun', label: '天气出行', text: '上海今明两天天气、温差与是否适合户外活动' },
  { iconKey: 'map-pin', label: '地点周边', text: '北京中关村软件园附近 2 公里内性价比高的工作餐推荐' },
  { iconKey: 'route', label: '公交路线', text: '从广州南站到中山大学的公共交通路线与大概耗时' },
  { iconKey: 'languages', label: '翻译润色', text: '把「很高兴能与贵方合作，期待下周的评审会议」译成专业英文商务邮件用语' },
  { iconKey: 'list-ordered', label: '要点总结', text: '用五条要点总结「低碳出行对个人和城市的好处」' },
  { iconKey: 'lightbulb', label: '概念科普', text: '用高中生能懂的话解释 RAG 检索增强生成是什么' },
  { iconKey: 'code', label: '代码示例', text: '用 Vue 3 组合式 API 写一个带防抖的搜索输入框示例' },
  { iconKey: 'image', label: '搜图建议', text: '搜索适合 PPT 封面的无版权、偏商务的抽象图关键词与合规使用提示' },
  { iconKey: 'plane', label: '旅行规划', text: '5 天 4 晚成都+都江堰亲子游，节奏轻松，标出大致预算区间' },
  { iconKey: 'film', label: '书影音', text: '推荐近五年高分纪录片，并说明每部适合什么观众' }
]

export const SUPER_AGENT_CHIPS = QUICK_CHIPS

export const HOME_FEATURE_BLOCKS = [
  {
    title: '超级智能体（联网、工具与长文）',
    items: [
      { iconKey: 'flame', label: '今日热点', text: '搜索今日热点新闻' },
      { iconKey: 'file-text', label: '研究型长文', text: '请基于网络检索，整理「中山大学校史、学科与科研特色」研究型长文，含背景、教学科研、社会贡献、参考来源，分章节叙述。' },
      { iconKey: 'clock', label: '时间日期', text: '现在是什么时间，今天是周几、农历？' },
      { iconKey: 'cloud-sun', label: '天气', text: '北京今天到明天天气、气温与是否适合晨跑' },
      { iconKey: 'map-pin', label: '周边推荐', text: '深圳南山区科技园附近喝下午茶、适合聊天久坐的店' },
      { iconKey: 'route', label: '路线规划', text: '从杭州东站到西湖断桥的公共交通+步行，大概耗时' },
      { iconKey: 'languages', label: '翻译', text: '将「我方将于三个工作日内提供修订版方案」润色为专业英文，语气中性' },
      { iconKey: 'list-ordered', label: '列要点', text: '用二级标题和条列，总结「大模型落地企业的五个常见坑及规避」' },
      { iconKey: 'lightbulb', label: '讲概念', text: '用比喻向文科生说明什么是向量数据库、为什么大模型要配合它' },
      { iconKey: 'code', label: '写代码', text: '用 Java 17 写一个可优雅关闭的异步任务线程池小示例，含注释' },
      { iconKey: 'image', label: '找图', text: '为「季度复盘 PPT」推荐几类搜图关键词与版权注意点' },
      { iconKey: 'plane', label: '行程', text: '3 天 2 晚武汉亲子：辛亥革命博物馆、东湖边轻松路线，别太累' },
      { iconKey: 'film', label: '影单', text: '推荐 5 部适合和伴侣一起看的爱情片，各一句话理由' },
      { iconKey: 'scale', label: '对比', text: '用表格对比 REST 与 gRPC 适用场景、优缺点、何时选型' }
    ]
  }
]
