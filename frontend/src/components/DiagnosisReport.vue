<script setup>
import { computed } from 'vue'
import { renderMarkdown } from '../markdown.js'

const props = defineProps({
  answer: { type: String, default: '' },
  demo: { type: Boolean, default: false }
})

const rendered = computed(() => renderMarkdown(props.answer))
</script>

<template>
  <section class="report">
    <div class="report-head">
      <span>诊断报告</span>
      <span v-if="demo" class="badge-demo">模拟数据</span>
    </div>
    <div class="markdown" v-html="rendered"></div>
  </section>
</template>